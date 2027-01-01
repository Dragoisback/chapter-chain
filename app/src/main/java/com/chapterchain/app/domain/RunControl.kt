package com.chapterchain.app.domain

interface RunClock {
    fun now(): Long
    suspend fun sleep(millis: Long)
}

/** Flags the service sets while a run is going. */
class RunControl {
    /** Stop at the next safe point, keeping the queue. */
    @Volatile
    var pauseRequested: Boolean = false

    /** The user pressed Stop. The service also cancels the run's coroutine. */
    @Volatile
    var stopRequested: Boolean = false
}

data class RunProgress(
    val batchId: Long,
    val accountName: String,
    val novelTitle: String,
    val completed: Int,
    val target: Int,
    val itemIndex: Int,
    val itemCount: Int,
    val phase: String,
)

fun interface RunProgressListener {
    fun onProgress(progress: RunProgress)
}

sealed interface RunOutcome {
    data class Completed(val batchId: Long, val trigger: RunTrigger) : RunOutcome
    data class Paused(val batchId: Long) : RunOutcome
    data class Failed(val batchId: Long, val errorLogId: Long, val report: ErrorReport) : RunOutcome
    data object NothingToDo : RunOutcome
}
