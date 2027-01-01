package com.chapterchain.app.domain

enum class NovelStatus { IDLE, CAUGHT_UP, ERROR }

enum class QueueStatus {
    PENDING, IN_PROGRESS, COMPLETED, CAUGHT_UP, FAILED, SKIPPED;

    /** True when the item needs no more work in this run. */
    val isFinished: Boolean get() = this == COMPLETED || this == CAUGHT_UP || this == SKIPPED
}

enum class BatchStatus {
    RUNNING, PAUSED_USER, PAUSED_ERROR, COMPLETED, DISCARDED;

    val isUnfinished: Boolean get() = this == RUNNING || this == PAUSED_USER || this == PAUSED_ERROR
}

/** MANUAL and AUTO cover every account; ACCOUNT and NOVEL are on-demand subsets. */
enum class RunTrigger {
    MANUAL, AUTO, ACCOUNT, NOVEL;

    val isFullCycle: Boolean get() = this == MANUAL || this == AUTO
}

enum class LogLevel { INFO, WARN, ERROR }

data class Account(
    val id: Long,
    val displayName: String,
    val profileName: String,
    val lastForceLoginAt: Long? = null,
    val lastDailyCheckInAt: Long? = null,
    /** Null means "use the global setting". */
    val forceReloginIntervalDays: Int? = null,
    val isEnabled: Boolean = true,
    val sortOrder: Int = 0,
    val hasCredentials: Boolean = true,
)

data class Novel(
    val id: Long,
    val accountId: Long,
    val title: String,
    val novelSlug: String,
    val lastVisitedChapterUrl: String,
    val lastVisitedChapterNumber: Int? = null,
    val lastVisitedChapterTitle: String? = null,
    val chaptersToUnlockPerRun: Int = 1,
    val isEnabled: Boolean = true,
    val status: NovelStatus = NovelStatus.IDLE,
    val lastRunTimestamp: Long? = null,
)

data class RunBatch(
    val id: Long,
    val trigger: RunTrigger,
    val status: BatchStatus,
    val createdAt: Long,
    val finishedAt: Long? = null,
    val errorLogId: Long? = null,
)

data class QueueItem(
    val id: Long,
    val batchId: Long,
    val accountId: Long,
    val novelId: Long,
    val position: Int,
    val targetChapters: Int,
    val completedChapters: Int = 0,
    val status: QueueStatus = QueueStatus.PENDING,
    val errorLogId: Long? = null,
)

/** Not a data class, so the password cannot end up in a log through toString(). */
class Credentials(val email: String, val password: String) {
    override fun toString(): String = "Credentials(redacted)"
}
