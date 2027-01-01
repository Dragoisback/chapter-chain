package com.chapterchain.app.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation

fun chapterUrl(slug: String, chapter: Int) = "https://www.wuxiaworld.com/novel/$slug/$slug-chapter-$chapter"

class FakeClock(var time: Long = 1_800_000_000_000L) : RunClock {
    override fun now(): Long = time
    override suspend fun sleep(millis: Long) {
        time += millis
    }
}

/** A stand-in for the website, shared by every fake session. */
class FakeSite {
    var chapterCount = 1000
    val opened = mutableListOf<String>()
    val verified = mutableListOf<String>()
    val checkIns = mutableListOf<Long>()
    val logins = mutableListOf<Long>()
    val signedOut = mutableSetOf<Long>()
    val unknownLogin = mutableSetOf<Long>()
    val buttonClicks = mutableListOf<String>()
    val navigatedLoads = mutableListOf<String>()
    var openSessions = 0
    var maxOpenSessions = 0
    var failVerifyOn: String? = null
    var loginFailure: RunFailure? = null
    var nextOverride: ((String) -> NextChapterResult?) = { null }
    var beforeVerifyReturns: suspend (String) -> Unit = {}
    var hangOn: String? = null
    val hanging = CompletableDeferred<Unit>()
}

class FakeSession(private val site: FakeSite, private val account: Account) : AccountSession {
    private var current: String? = null

    init {
        site.openSessions++
        site.maxOpenSessions = maxOf(site.maxOpenSessions, site.openSessions)
    }

    override suspend fun loginStatus(): LoginStatus = when (account.id) {
        in site.signedOut -> LoginStatus.OUT
        in site.unknownLogin -> LoginStatus.UNKNOWN
        else -> LoginStatus.IN
    }

    override suspend fun forceLogin(credentials: Credentials) {
        site.loginFailure?.let { throw it }
        site.logins += account.id
        site.signedOut -= account.id
        site.unknownLogin -= account.id
    }

    override suspend fun dailyCheckIn(pauseMillis: Long, sleep: suspend (Long) -> Unit) {
        sleep(pauseMillis)
        site.checkIns += account.id
    }

    override suspend fun openSavedChapter(url: String) {
        site.opened += url
        current = url
    }

    override suspend fun findNextChapter(novelSlug: String): NextChapterResult {
        val here = checkNotNull(current)
        site.nextOverride(here)?.let { return it }
        val number = here.substringAfterLast('-').toInt()
        return if (number >= site.chapterCount) {
            NextChapterResult.CaughtUp
        } else {
            NextChapterResult.Found(chapterUrl(novelSlug, number + 1), "fake")
        }
    }

    override suspend fun clickNextButton(novelSlug: String): String {
        val here = checkNotNull(current)
        val number = here.substringAfterLast('-').toInt()
        val url = chapterUrl(novelSlug, number + 1)
        site.buttonClicks += url
        current = url
        return url
    }

    override suspend fun openAndVerify(
        url: String,
        novelSlug: String,
        settings: RunSettings,
        alreadyNavigated: Boolean,
    ): VerifiedChapter {
        if (!alreadyNavigated) site.navigatedLoads += url
        if (url == site.hangOn) {
            site.hanging.complete(Unit)
            awaitCancellation()
        }
        if (url == site.failVerifyOn) {
            throw RunFailure(
                FailureCategory.HYDRATION_TIMEOUT,
                "Timed out",
                FailureDiagnostics(targetUrl = url, hydrationJson = """{"ready":false,"timedOut":true}"""),
            )
        }
        site.beforeVerifyReturns(url)
        current = url
        site.verified += url
        val number = url.substringAfterLast('-').toInt()
        return VerifiedChapter(url, "Chapter $number", number)
    }

    override suspend fun describe(): FailureDiagnostics =
        FailureDiagnostics(currentUrl = current, consoleMessages = listOf("console line"))

    override suspend fun close() {
        site.openSessions--
    }
}

class FakeStore : RunStore {
    val accountList = mutableListOf<Account>()
    val novelList = mutableListOf<Novel>()
    val batches = mutableListOf<RunBatch>()
    val queue = mutableListOf<QueueItem>()
    val errors = mutableListOf<ErrorReport>()
    val messages = mutableListOf<String>()
    val noCredentials = mutableSetOf<Long>()
    private var nextId = 1000L

    fun novelNow(id: Long) = novelList.first { it.id == id }
    fun accountNow(id: Long) = accountList.first { it.id == id }
    fun itemFor(novelId: Long) = queue.last { it.novelId == novelId }

    private fun updateNovel(id: Long, change: (Novel) -> Novel) {
        val i = novelList.indexOfFirst { it.id == id }
        if (i >= 0) novelList[i] = change(novelList[i])
    }

    private fun updateAccount(id: Long, change: (Account) -> Account) {
        val i = accountList.indexOfFirst { it.id == id }
        if (i >= 0) accountList[i] = change(accountList[i])
    }

    override suspend fun batch(id: Long) = batches.firstOrNull { it.id == id }
    override suspend fun unfinishedBatch() = batches.lastOrNull { it.status.isUnfinished }

    override suspend fun createBatch(trigger: RunTrigger, createdAt: Long, items: List<PlannedItem>): Long {
        val id = nextId++
        batches += RunBatch(id, trigger, BatchStatus.RUNNING, createdAt)
        items.forEachIndexed { index, item ->
            queue += QueueItem(nextId++, id, item.accountId, item.novelId, index, item.targetChapters)
        }
        return id
    }

    override suspend fun items(batchId: Long) = queue.filter { it.batchId == batchId }
    override suspend fun accounts() = accountList.toList()
    override suspend fun novels() = novelList.toList()
    override suspend fun account(id: Long) = accountList.firstOrNull { it.id == id }
    override suspend fun novel(id: Long) = novelList.firstOrNull { it.id == id }

    override suspend fun credentials(accountId: Long) =
        if (accountId in noCredentials) null else Credentials("reader$accountId@example.com", "secret-$accountId")

    override suspend fun setBatchStatus(batchId: Long, status: BatchStatus, errorLogId: Long?, finishedAt: Long?) {
        val i = batches.indexOfFirst { it.id == batchId }
        batches[i] = batches[i].copy(status = status, errorLogId = errorLogId, finishedAt = finishedAt)
    }

    override suspend fun setItemStatus(itemId: Long, status: QueueStatus, errorLogId: Long?) {
        val i = queue.indexOfFirst { it.id == itemId }
        queue[i] = queue[i].copy(status = status, errorLogId = errorLogId)
    }

    override suspend fun advanceChapter(
        itemId: Long,
        novelId: Long,
        expectedUrl: String,
        chapter: VerifiedChapter,
        now: Long,
    ): Boolean {
        val novel = novelList.firstOrNull { it.id == novelId } ?: return false
        if (novel.lastVisitedChapterUrl != expectedUrl) return false
        updateNovel(novelId) {
            it.copy(
                lastVisitedChapterUrl = chapter.url,
                lastVisitedChapterNumber = chapter.number,
                lastVisitedChapterTitle = chapter.title,
                lastRunTimestamp = now,
            )
        }
        val i = queue.indexOfFirst { it.id == itemId }
        queue[i] = queue[i].copy(completedChapters = queue[i].completedChapters + 1)
        return true
    }

    override suspend fun setNovelStatus(novelId: Long, status: NovelStatus, lastRunAt: Long) =
        updateNovel(novelId) { it.copy(status = status, lastRunTimestamp = lastRunAt) }

    override suspend fun recordForcedLogin(accountId: Long, at: Long) =
        updateAccount(accountId) { it.copy(lastForceLoginAt = at) }

    override suspend fun recordCheckIn(accountId: Long, at: Long) =
        updateAccount(accountId) { it.copy(lastDailyCheckInAt = at) }

    override suspend fun log(level: LogLevel, message: String, accountId: Long?, novelId: Long?, batchId: Long?) {
        messages += "$level $message"
    }

    override suspend fun saveError(report: ErrorReport): Long {
        errors += report
        return nextId++
    }
}
