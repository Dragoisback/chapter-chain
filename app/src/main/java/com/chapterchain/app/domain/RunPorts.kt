package com.chapterchain.app.domain

/** What the run engine needs from a browser signed in as one account. */
enum class LoginStatus { IN, OUT, UNKNOWN }

interface AccountSession {
    /** Loads the site if needed and reports whether this account's profile is signed in, out, or unknown. */
    suspend fun loginStatus(): LoginStatus

    /** Wipes this account's session and signs in again. Throws [RunFailure]. */
    suspend fun forceLogin(credentials: Credentials)

    /** Visits the home page and stays there so the daily check-in registers. */
    suspend fun dailyCheckIn(pauseMillis: Long, sleep: suspend (Long) -> Unit)

    /** Loads an already-unlocked chapter so its next-chapter link can be read. */
    suspend fun openSavedChapter(url: String)

    suspend fun findNextChapter(novelSlug: String): NextChapterResult

    /** Clicks a button-only Next control after delays/pause checks and returns the navigated chapter URL. */
    suspend fun clickNextButton(novelSlug: String): String

    /**
     * Loads a chapter and returns only once it is verifiably unlocked and rendered. Throws [RunFailure].
     * [alreadyNavigated] means a click has just opened it, so the click is given time to finish first.
     */
    suspend fun openAndVerify(
        url: String,
        novelSlug: String,
        settings: RunSettings,
        alreadyNavigated: Boolean = false,
    ): VerifiedChapter

    /** Best-effort context for an error log. Must not throw. */
    suspend fun describe(): FailureDiagnostics

    suspend fun close()
}

sealed interface NextChapterResult {
    data class Found(val url: String, val via: String) : NextChapterResult
    data object NextButton : NextChapterResult
    data object CaughtUp : NextChapterResult
    data class NoNavigation(val diagnostics: FailureDiagnostics) : NextChapterResult
}

data class VerifiedChapter(
    val url: String,
    val title: String?,
    val number: Int?,
    val novelTitle: String? = null,
)

/** Opens a fresh browser bound to the account's isolated profile. */
fun interface SessionFactory {
    suspend fun open(account: Account): AccountSession
}

data class PlannedItem(val accountId: Long, val novelId: Long, val targetChapters: Int)

data class ErrorReport(
    val timestamp: Long,
    val category: FailureCategory,
    val message: String,
    val accountId: Long? = null,
    val accountName: String? = null,
    val novelId: Long? = null,
    val novelTitle: String? = null,
    val batchId: Long? = null,
    val completedChapters: Int? = null,
    val targetChapters: Int? = null,
    val diagnostics: FailureDiagnostics = FailureDiagnostics(),
    val stackTrace: String = "",
)

/** Persistence used by the run engine. The Room implementation lives in the runner package. */
interface RunStore {
    suspend fun batch(id: Long): RunBatch?
    suspend fun unfinishedBatch(): RunBatch?
    suspend fun createBatch(trigger: RunTrigger, createdAt: Long, items: List<PlannedItem>): Long
    suspend fun items(batchId: Long): List<QueueItem>
    suspend fun accounts(): List<Account>
    suspend fun novels(): List<Novel>
    suspend fun account(id: Long): Account?
    suspend fun novel(id: Long): Novel?
    suspend fun credentials(accountId: Long): Credentials?
    suspend fun setBatchStatus(batchId: Long, status: BatchStatus, errorLogId: Long? = null, finishedAt: Long? = null)
    suspend fun setItemStatus(itemId: Long, status: QueueStatus, errorLogId: Long? = null)

    /**
     * In one transaction: move the novel's saved chapter to [chapter] and count it against the queue
     * item. Returns false, changing nothing, if the saved URL is no longer [expectedUrl].
     */
    suspend fun advanceChapter(itemId: Long, novelId: Long, expectedUrl: String, chapter: VerifiedChapter, now: Long): Boolean

    suspend fun setNovelStatus(novelId: Long, status: NovelStatus, lastRunAt: Long)
    suspend fun recordForcedLogin(accountId: Long, at: Long)
    suspend fun recordCheckIn(accountId: Long, at: Long)
    suspend fun log(level: LogLevel, message: String, accountId: Long? = null, novelId: Long? = null, batchId: Long? = null)
    suspend fun saveError(report: ErrorReport): Long
}
