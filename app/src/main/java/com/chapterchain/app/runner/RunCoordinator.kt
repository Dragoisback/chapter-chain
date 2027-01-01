package com.chapterchain.app.runner

import com.chapterchain.app.data.db.AppDatabase
import com.chapterchain.app.data.settings.SettingsRepository
import com.chapterchain.app.domain.AutoAction
import com.chapterchain.app.domain.BatchController
import com.chapterchain.app.domain.BatchStatus
import com.chapterchain.app.domain.ErrorReport
import com.chapterchain.app.domain.FailureCategory
import com.chapterchain.app.domain.RunClock
import com.chapterchain.app.domain.RunControl
import com.chapterchain.app.domain.RunEngine
import com.chapterchain.app.domain.RunOutcome
import com.chapterchain.app.domain.RunProgress
import com.chapterchain.app.domain.RunScope
import com.chapterchain.app.domain.RunStore
import com.chapterchain.app.domain.RunTrigger
import com.chapterchain.app.domain.ScheduleMath
import com.chapterchain.app.domain.SessionFactory
import com.chapterchain.app.domain.StartResult
import com.chapterchain.app.scheduler.AutoRunScheduler
import com.chapterchain.app.webview.ProfileManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

sealed interface RunCommand {
    data class Start(val scope: RunScope, val trigger: RunTrigger) : RunCommand
    data object Resume : RunCommand

    /** From an alarm or the watchdog: starts or resumes only if the schedule says so. */
    data object Auto : RunCommand
}

data class LiveRun(val progress: RunProgress? = null, val pausing: Boolean = false)

sealed interface RunResult {
    data object Busy : RunResult
    data object NothingToDo : RunResult
    data object Blocked : RunResult
    data object Unsupported : RunResult
    data class Finished(val outcome: RunOutcome) : RunResult
}

object SystemRunClock : RunClock {
    override fun now(): Long = System.currentTimeMillis()
    override suspend fun sleep(millis: Long) = delay(millis)
}

/** The one place a run is started, so that two can never be active at once. */
class RunCoordinator(
    private val database: AppDatabase,
    private val store: RunStore,
    private val sessions: SessionFactory,
    private val settings: SettingsRepository,
    private val profiles: ProfileManager,
    private val scheduler: AutoRunScheduler,
    private val clock: RunClock = SystemRunClock,
) {
    private val mutex = Mutex()
    private val batches = BatchController(store, clock)
    private val liveState = MutableStateFlow<LiveRun?>(null)

    @Volatile
    private var control: RunControl? = null

    /** Non-null while a run is active in this process. */
    val live: StateFlow<LiveRun?> = liveState.asStateFlow()

    val isActive: Boolean get() = mutex.isLocked

    fun requestPause() {
        val current = control ?: return
        current.pauseRequested = true
        liveState.update { it?.copy(pausing = true) }
    }

    /** The caller also cancels the coroutine running [run]. */
    fun requestStop() {
        control?.stopRequested = true
    }

    private sealed interface Prepared {
        data class Batch(val id: Long) : Prepared
        data class Stop(val result: RunResult) : Prepared
    }

    suspend fun run(command: RunCommand, onProgress: (RunProgress) -> Unit): RunResult {
        if (!mutex.tryLock()) return RunResult.Busy
        val runControl = RunControl()
        control = runControl
        liveState.value = LiveRun()
        var needsReschedule = false
        try {
            if (!profiles.isSupported) return RunResult.Unsupported
            val batchId = when (val prepared = prepare(command)) {
                is Prepared.Stop -> {
                    if (prepared.result is RunResult.Finished) needsReschedule = true
                    return prepared.result
                }
                is Prepared.Batch -> prepared.id
            }
            needsReschedule = true
            val engine = RunEngine(
                store = store,
                sessions = sessions,
                clock = clock,
                settings = { settings.current().run },
                control = runControl,
                progress = { progress ->
                    liveState.update { it?.copy(progress = progress) }
                    onProgress(progress)
                },
            )
            val outcome = engine.run(batchId)
            when (outcome) {
                is RunOutcome.Completed ->
                    if (outcome.trigger.isFullCycle) settings.setLastFullCycleCompletedAt(clock.now())
                is RunOutcome.Failed -> settings.setAutoSchedulePaused(true)
                is RunOutcome.Paused, RunOutcome.NothingToDo -> Unit
            }
            return RunResult.Finished(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            needsReschedule = true
            return RunResult.Finished(recordFault("The run stopped unexpectedly.", e))
        } finally {
            control = null
            liveState.value = null
            mutex.unlock()
            if (needsReschedule) withContext(NonCancellable) { reschedule() }
        }
    }

    private suspend fun prepare(command: RunCommand): Prepared = when (command) {
        is RunCommand.Start -> when (val start = batches.start(command.scope, command.trigger)) {
            is StartResult.Ready -> Prepared.Batch(start.batchId)
            is StartResult.Blocked -> Prepared.Stop(RunResult.Blocked)
            StartResult.NothingToRun -> Prepared.Stop(RunResult.NothingToDo)
        }

        RunCommand.Resume -> {
            settings.setAutoSchedulePaused(false)
            batches.resume()?.let { Prepared.Batch(it) } ?: Prepared.Stop(RunResult.NothingToDo)
        }

        RunCommand.Auto -> prepareAuto()
    }

    private suspend fun prepareAuto(): Prepared {
        val nothing = Prepared.Stop(RunResult.NothingToDo)
        val unfinished = database.batchDao().unfinished()
        return when (pendingAutoAction()) {
            AutoAction.NONE -> nothing
            AutoAction.START -> {
                val start = batches.start(RunScope.All, RunTrigger.AUTO)
                if (start is StartResult.Ready) {
                    Prepared.Batch(start.batchId)
                } else {
                    // Nothing is switched on: count the cycle so the alarm does not keep firing.
                    settings.setLastFullCycleCompletedAt(clock.now())
                    nothing
                }
            }

            AutoAction.RESUME_INTERRUPTED -> {
                if (unfinished != null && unfinished.autoResumeCount >= MAX_AUTO_RESUMES) {
                    val failed = recordFault(
                        "The run was interrupted ${unfinished.autoResumeCount} times. Check battery settings.",
                        null,
                    )
                    Prepared.Stop(RunResult.Finished(failed))
                } else {
                    if (unfinished != null) database.batchDao().countAutoResume(unfinished.id)
                    batches.resume()?.let { Prepared.Batch(it) } ?: nothing
                }
            }
        }
    }

    /** For a fault outside any one novel: stop, pause the schedule and keep a log. */
    private suspend fun recordFault(message: String, cause: Exception?): RunOutcome {
        val batch = store.unfinishedBatch() ?: return RunOutcome.NothingToDo
        val report = ErrorReport(
            timestamp = clock.now(),
            category = FailureCategory.UNEXPECTED,
            message = cause?.message?.let { "$message $it" } ?: message,
            batchId = batch.id,
            stackTrace = cause?.stackTraceToString().orEmpty(),
        )
        val logId = store.saveError(report)
        store.setBatchStatus(batch.id, BatchStatus.PAUSED_ERROR, errorLogId = logId)
        settings.setAutoSchedulePaused(true)
        return RunOutcome.Failed(batch.id, logId, report)
    }

    suspend fun pendingAutoAction(): AutoAction {
        val current = settings.current()
        return ScheduleMath.autoAction(
            fullAutoRun = current.fullAutoRun,
            paused = current.autoSchedulePaused,
            unfinished = store.unfinishedBatch()?.status,
            lastFullCycleAt = current.lastFullCycleCompletedAt,
            now = clock.now(),
        )
    }

    /** Drops the unfinished queue. Returns false if there is none or a run is active. */
    suspend fun discard(): Boolean {
        if (!mutex.tryLock()) return false
        try {
            val unfinished = store.unfinishedBatch() ?: return false
            batches.discard()
            // Some novels may already have advanced, so the timer starts over instead of firing at once.
            if (unfinished.trigger.isFullCycle) settings.setLastFullCycleCompletedAt(clock.now())
            settings.setAutoSchedulePaused(false)
        } finally {
            mutex.unlock()
        }
        reschedule()
        return true
    }

    /** Brings alarms in line with the settings and the state of the queue. */
    suspend fun reschedule() {
        scheduler.apply(settings.current(), store.unfinishedBatch()?.status, clock.now())
    }

    private companion object {
        const val MAX_AUTO_RESUMES = 3
    }
}
