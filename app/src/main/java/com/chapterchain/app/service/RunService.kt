package com.chapterchain.app.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.chapterchain.app.AppContainer
import com.chapterchain.app.ChapterChainApp
import com.chapterchain.app.domain.RunOutcome
import com.chapterchain.app.domain.RunScope
import com.chapterchain.app.domain.RunTrigger
import com.chapterchain.app.runner.RunCommand
import com.chapterchain.app.runner.RunResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps a run alive in the foreground. It holds a partial wake lock for the whole run, because the
 * waits between chapters would otherwise stall with the screen off.
 */
class RunService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val container: AppContainer get() = (application as ChapterChainApp).container

    override fun onCreate() {
        super.onCreate()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ChapterChain:run")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                container.coordinator.requestPause()
                val live = container.coordinator.live.value
                if (live != null) container.notifications.showRunning(live.progress, live.pausing)
                if (job?.isActive != true) stopSelf(startId)
            }

            ACTION_STOP -> {
                container.coordinator.requestStop()
                val running = job
                if (running?.isActive == true) running.cancel() else stopSelf(startId)
            }

            ACTION_RUN -> {
                // Must happen straight away, whatever the command turns out to be.
                ServiceCompat.startForeground(
                    this,
                    Notifications.ID_RUNNING,
                    container.notifications.running(null, false),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
                val command = intent.command()
                if (job?.isActive != true) job = scope.launch { execute(command) }
            }

            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private suspend fun execute(command: RunCommand) {
        val notifications = container.notifications
        try {
            wakeLock?.acquire(WAKE_LOCK_MILLIS)
            notifications.clearError()
            val result = container.coordinator.run(command) { progress ->
                wakeLock?.acquire(WAKE_LOCK_MILLIS)
                notifications.showRunning(progress, container.coordinator.live.value?.pausing == true)
            }
            when (result) {
                is RunResult.Finished -> when (val outcome = result.outcome) {
                    is RunOutcome.Failed -> notifications.showError(outcome.report, outcome.errorLogId)
                    is RunOutcome.Completed -> notifications.showCompleted()
                    is RunOutcome.Paused, RunOutcome.NothingToDo -> Unit
                }

                RunResult.Unsupported -> notifications.showUnsupported()
                RunResult.Busy, RunResult.Blocked, RunResult.NothingToDo -> Unit
            }
        } finally {
            wakeLock?.let { if (it.isHeld) it.release() }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_RUN = "com.chapterchain.app.action.RUN"
        const val ACTION_PAUSE = "com.chapterchain.app.action.PAUSE"
        const val ACTION_STOP = "com.chapterchain.app.action.STOP"

        private const val EXTRA_COMMAND = "command"
        private const val EXTRA_TRIGGER = "trigger"
        private const val EXTRA_ACCOUNT = "account"
        private const val EXTRA_NOVEL = "novel"
        private const val WAKE_LOCK_MILLIS = 30 * 60_000L

        /** Returns false if Android will not start a foreground service from where the app is now. */
        fun send(context: Context, command: RunCommand): Boolean {
            val intent = Intent(context, RunService::class.java).setAction(ACTION_RUN)
            when (command) {
                RunCommand.Resume -> intent.putExtra(EXTRA_COMMAND, "resume")
                RunCommand.Auto -> intent.putExtra(EXTRA_COMMAND, "auto")
                is RunCommand.Start -> {
                    intent.putExtra(EXTRA_COMMAND, "start")
                    intent.putExtra(EXTRA_TRIGGER, command.trigger.name)
                    when (val target = command.scope) {
                        RunScope.All -> Unit
                        is RunScope.SingleAccount -> intent.putExtra(EXTRA_ACCOUNT, target.accountId)
                        is RunScope.SingleNovel -> intent.putExtra(EXTRA_NOVEL, target.novelId)
                    }
                }
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: IllegalStateException) {
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, RunService::class.java).setAction(ACTION_STOP))
            } catch (e: IllegalStateException) {
                // Service is not running or cannot be started from the background; coordinator already saw stop.
            }
        }

        private fun Intent.command(): RunCommand = when (getStringExtra(EXTRA_COMMAND)) {
            "resume" -> RunCommand.Resume
            "start" -> {
                val runScope = when {
                    hasExtra(EXTRA_NOVEL) -> RunScope.SingleNovel(getLongExtra(EXTRA_NOVEL, -1))
                    hasExtra(EXTRA_ACCOUNT) -> RunScope.SingleAccount(getLongExtra(EXTRA_ACCOUNT, -1))
                    else -> RunScope.All
                }
                RunCommand.Start(runScope, RunTrigger.valueOf(getStringExtra(EXTRA_TRIGGER) ?: RunTrigger.MANUAL.name))
            }

            else -> RunCommand.Auto
        }
    }
}
