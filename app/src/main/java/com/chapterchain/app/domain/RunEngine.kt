package com.chapterchain.app.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/**
 * Works through a saved queue, one novel at a time.
 *
 * Any chapter load can spend currency, so two rules drive the design:
 *  - a chapter is recorded only after it is verifiably unlocked, and recorded straight away;
 *  - finished queue items are never picked up again.
 */
class RunEngine(
    private val store: RunStore,
    private val sessions: SessionFactory,
    private val clock: RunClock,
    private val settings: suspend () -> RunSettings,
    private val control: RunControl,
    private val progress: RunProgressListener = RunProgressListener { },
    private val random: Random = Random.Default,
) {
    private class PauseSignal : RuntimeException()

    private class RunState(val batch: RunBatch) {
        var accountId: Long? = null
        var session: AccountSession? = null
        var novelsStarted = 0

        suspend fun closeSession() {
            val current = session ?: return
            session = null
            accountId = null
            runCatching { current.close() }
        }
    }

    private class ItemContext(val item: QueueItem, val account: Account, val novel: Novel, val index: Int, val count: Int)

    suspend fun run(batchId: Long): RunOutcome {
        val batch = store.batch(batchId)?.takeIf { it.status.isUnfinished } ?: return RunOutcome.NothingToDo
        store.setBatchStatus(batchId, BatchStatus.RUNNING)
        val state = RunState(batch)
        try {
            while (true) {
                val items = store.items(batchId).sortedBy { it.position }
                val index = items.indexOfFirst {
                    it.status == QueueStatus.PENDING || it.status == QueueStatus.IN_PROGRESS
                }
                if (index < 0) break
                checkPause()
                val failure = processItem(state, items[index], index, items.size)
                if (failure != null) return failure
            }
            store.setBatchStatus(batchId, BatchStatus.COMPLETED, finishedAt = clock.now())
            store.log(LogLevel.INFO, "Run finished", batchId = batchId)
            return RunOutcome.Completed(batchId, batch.trigger)
        } catch (e: PauseSignal) {
            store.setBatchStatus(batchId, BatchStatus.PAUSED_USER)
            store.log(LogLevel.INFO, "Run paused", batchId = batchId)
            return RunOutcome.Paused(batchId)
        } catch (e: CancellationException) {
            // Stop leaves the run paused. Any other cancellation (the system ending the service)
            // leaves it marked as running, so it can be picked up again.
            if (control.stopRequested) {
                withContext(NonCancellable) { store.setBatchStatus(batchId, BatchStatus.PAUSED_USER) }
            }
            throw e
        } finally {
            withContext(NonCancellable) { state.closeSession() }
        }
    }

    private suspend fun processItem(state: RunState, item: QueueItem, index: Int, count: Int): RunOutcome.Failed? {
        val account = store.account(item.accountId)
        val novel = store.novel(item.novelId)
        if (account == null || novel == null || novel.accountId != account.id ||
            !isEligible(state.batch.trigger, account, novel)
        ) {
            store.setItemStatus(item.id, QueueStatus.SKIPPED)
            store.log(
                LogLevel.WARN,
                "Skipped a queued novel that was removed, moved or switched off",
                accountId = item.accountId,
                novelId = item.novelId,
                batchId = item.batchId,
            )
            return null
        }
        val context = ItemContext(item, account, novel, index, count)
        val runSettings = settings().sanitized()

        if (state.novelsStarted > 0) {
            report(context, "Waiting before the next novel", item.completedChapters)
            pausableSleep(runSettings.interDelay.pickMillis(random))
        }
        state.novelsStarted++

        var insideNovel = false
        try {
            val session = sessionFor(state, context, runSettings)
            insideNovel = true
            runNovel(session, context, runSettings)
        } catch (e: PauseSignal) {
            throw e
        } catch (e: CancellationException) {
            // A timeout from some inner scope is a real failure; our own cancellation is not.
            if (!currentCoroutineContext().isActive) throw e
            return fail(state, context, insideNovel, e)
        } catch (e: Exception) {
            return fail(state, context, insideNovel, e)
        }
        return null
    }

    /** Returns the browser for this account, doing the start-of-turn steps when the account changes. */
    private suspend fun sessionFor(state: RunState, context: ItemContext, runSettings: RunSettings): AccountSession {
        val account = context.account
        val completed = context.item.completedChapters
        val current = state.session
        if (current != null && state.accountId == account.id) {
            if (current.loginStatus() == LoginStatus.OUT) signIn(current, context)
            return current
        }
        state.closeSession()
        report(context, "Opening the account browser", completed)
        val session = sessions.open(account)
        state.session = session
        state.accountId = account.id

        report(context, "Checking sign-in", completed)
        if (isLoginDue(account, runSettings) || session.loginStatus() == LoginStatus.OUT) signIn(session, context)
        checkPause()
        dailyCheckIn(session, context, state.batch, runSettings)
        return session
    }

    private fun isLoginDue(account: Account, runSettings: RunSettings): Boolean {
        val last = account.lastForceLoginAt ?: return true
        val days = (account.forceReloginIntervalDays ?: runSettings.reloginIntervalDays).coerceAtLeast(1)
        return clock.now() - last >= days * DAY_MILLIS
    }

    private suspend fun signIn(session: AccountSession, context: ItemContext) {
        val account = context.account
        val credentials = store.credentials(account.id) ?: throw RunFailure(
            FailureCategory.MISSING_CREDENTIALS,
            "Add the email and password for ${account.displayName}, then resume.",
        )
        report(context, "Signing in", context.item.completedChapters)
        session.forceLogin(credentials)
        store.recordForcedLogin(account.id, clock.now())
        store.log(LogLevel.INFO, "Signed in to ${account.displayName}", accountId = account.id, batchId = context.item.batchId)
    }

    private suspend fun dailyCheckIn(
        session: AccountSession,
        context: ItemContext,
        batch: RunBatch,
        runSettings: RunSettings,
    ) {
        val account = store.account(context.account.id) ?: return
        val last = account.lastDailyCheckInAt
        // Once per run. A run resumed on a later UTC day (the site's daily reset) checks in again.
        if (last != null && last >= batch.createdAt && utcDay(last) == utcDay(clock.now())) return
        report(context, "Daily check-in", context.item.completedChapters)
        session.dailyCheckIn(runSettings.checkInPauseSeconds * 1000L, ::pausableSleep)
        store.recordCheckIn(account.id, clock.now())
        store.log(LogLevel.INFO, "Daily check-in done for ${account.displayName}", accountId = account.id, batchId = batch.id)
    }

    private suspend fun runNovel(session: AccountSession, context: ItemContext, runSettings: RunSettings) {
        val item = context.item
        val novel = context.novel
        var completed = item.completedChapters
        var onScreen: String? = null
        store.setItemStatus(item.id, QueueStatus.IN_PROGRESS)

        while (completed < item.targetChapters) {
            checkPause()
            val saved = store.novel(novel.id)?.lastVisitedChapterUrl
            if (saved == null) {
                store.setItemStatus(item.id, QueueStatus.SKIPPED)
                return
            }
            if (!ChapterUrls.isSameChapter(onScreen, saved)) {
                report(context, "Opening the saved chapter", completed)
                session.openSavedChapter(saved)
                onScreen = saved
            }
            report(context, "Looking for the next chapter", completed)
            when (val next = session.findNextChapter(novel.novelSlug)) {
                NextChapterResult.CaughtUp -> {
                    store.setItemStatus(item.id, QueueStatus.CAUGHT_UP)
                    store.setNovelStatus(novel.id, NovelStatus.CAUGHT_UP, clock.now())
                    store.log(LogLevel.INFO, "${novel.title}: caught up", novel.accountId, novel.id, item.batchId)
                    return
                }

                is NextChapterResult.NoNavigation -> throw RunFailure(
                    FailureCategory.NAVIGATION_NOT_DETECTED,
                    "The chapter loaded, but no next or previous controls could be identified.",
                    next.diagnostics,
                )

                is NextChapterResult.Found, NextChapterResult.NextButton -> {
                    val isButton = next is NextChapterResult.NextButton
                    val preCheckedTarget = if (next is NextChapterResult.Found) {
                        checkedNext(next.url, novel, saved)
                    } else {
                        null
                    }
                    if (completed > 0) {
                        report(context, "Waiting before the next chapter", completed)
                        pausableSleep(runSettings.intraDelay.pickMillis(random))
                    }
                    checkPause()
                    report(context, "Unlocking the next chapter", completed)
                    val target = preCheckedTarget ?: checkedNext(session.clickNextButton(novel.novelSlug), novel, saved)
                    val chapter = session.openAndVerify(
                        url = target,
                        novelSlug = novel.novelSlug,
                        settings = runSettings,
                        alreadyNavigated = isButton,
                    )
                    clock.sleep(runSettings.settleDelaySeconds * 1000L)
                    val advanced = withContext(NonCancellable) {
                        store.advanceChapter(item.id, novel.id, saved, chapter, clock.now())
                    }
                    if (!advanced) {
                        store.setItemStatus(item.id, QueueStatus.SKIPPED)
                        store.log(
                            LogLevel.WARN,
                            "${novel.title}: saved chapter was edited during the run, novel skipped",
                            novel.accountId,
                            novel.id,
                            item.batchId,
                        )
                        return
                    }
                    completed++
                    onScreen = chapter.url
                    store.log(
                        LogLevel.INFO,
                        "${novel.title}: reached ${chapter.title ?: chapter.url} ($completed/${item.targetChapters})",
                        novel.accountId,
                        novel.id,
                        item.batchId,
                    )
                    report(context, "Chapter unlocked", completed)
                }
            }
        }
        store.setItemStatus(item.id, QueueStatus.COMPLETED)
        store.setNovelStatus(novel.id, NovelStatus.IDLE, clock.now())
    }

    /** Refuses a "next" link that leaves the novel, stays put or clearly goes backwards. */
    private fun checkedNext(url: String, novel: Novel, current: String): String {
        val ref = ChapterUrls.parse(url)
        if (ref == null ||
            !ref.novelSlug.equals(novel.novelSlug, ignoreCase = true) ||
            ChapterUrls.isSameChapter(ref.url, current) ||
            ChapterUrls.isEarlierInSameSeries(ref.url, current)
        ) {
            throw RunFailure(
                FailureCategory.NAVIGATION_NOT_DETECTED,
                "The link picked as \"next\" is not a later chapter of ${novel.title}.",
                FailureDiagnostics(currentUrl = current, targetUrl = url),
            )
        }
        return ref.url
    }

    private suspend fun fail(
        state: RunState,
        context: ItemContext,
        insideNovel: Boolean,
        error: Exception,
    ): RunOutcome.Failed {
        val failure = error as? RunFailure
        val described = withTimeoutOrNull(DESCRIBE_TIMEOUT_MILLIS) {
            runCatching { state.session?.describe() }.getOrNull()
        }
        val diagnostics = (failure?.diagnostics ?: FailureDiagnostics()).filledFrom(described)
        return withContext(NonCancellable) {
            val item = context.item
            val completed = store.items(state.batch.id).firstOrNull { it.id == item.id }?.completedChapters
                ?: item.completedChapters
            val now = clock.now()
            val report = ErrorReport(
                timestamp = now,
                category = failure?.category ?: FailureCategory.UNEXPECTED,
                message = error.message ?: error.javaClass.simpleName,
                accountId = context.account.id,
                accountName = context.account.displayName,
                novelId = context.novel.id,
                novelTitle = context.novel.title,
                batchId = state.batch.id,
                completedChapters = completed,
                targetChapters = item.targetChapters,
                diagnostics = diagnostics,
                stackTrace = error.stackTraceToString(),
            )
            val logId = store.saveError(report)
            store.setItemStatus(item.id, QueueStatus.FAILED, logId)
            // A sign-in or check-in failure is not the novel's fault, so it keeps its status.
            if (insideNovel) store.setNovelStatus(context.novel.id, NovelStatus.ERROR, now)
            store.setBatchStatus(state.batch.id, BatchStatus.PAUSED_ERROR, errorLogId = logId)
            RunOutcome.Failed(state.batch.id, logId, report)
        }
    }

    private fun report(context: ItemContext, phase: String, completed: Int) {
        progress.onProgress(
            RunProgress(
                batchId = context.item.batchId,
                accountName = context.account.displayName,
                novelTitle = context.novel.title,
                completed = completed,
                target = context.item.targetChapters,
                itemIndex = context.index + 1,
                itemCount = context.count,
                phase = phase,
            ),
        )
    }

    private fun isEligible(trigger: RunTrigger, account: Account, novel: Novel): Boolean = when (trigger) {
        RunTrigger.NOVEL -> true
        RunTrigger.ACCOUNT -> novel.isEnabled
        RunTrigger.MANUAL, RunTrigger.AUTO -> account.isEnabled && novel.isEnabled
    }

    private fun checkPause() {
        if (control.pauseRequested) throw PauseSignal()
    }

    private suspend fun pausableSleep(millis: Long) {
        var left = millis
        while (left > 0) {
            checkPause()
            val step = minOf(left, PAUSE_POLL_MILLIS)
            clock.sleep(step)
            left -= step
        }
        checkPause()
    }

    private fun utcDay(millis: Long): Long = Math.floorDiv(millis, DAY_MILLIS)

    private fun FailureDiagnostics.filledFrom(other: FailureDiagnostics?): FailureDiagnostics =
        if (other == null) {
            this
        } else {
            copy(
                currentUrl = currentUrl ?: other.currentUrl,
                targetUrl = targetUrl ?: other.targetUrl,
                pageTitle = pageTitle ?: other.pageTitle,
                webViewDetails = webViewDetails ?: other.webViewDetails,
                hydrationJson = hydrationJson ?: other.hydrationJson,
                consoleMessages = consoleMessages.ifEmpty { other.consoleMessages },
            )
        }

    private companion object {
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
        const val PAUSE_POLL_MILLIS = 500L
        const val DESCRIBE_TIMEOUT_MILLIS = 10_000L
    }
}
