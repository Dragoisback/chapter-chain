package com.chapterchain.app.domain

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

private const val DAY = 24L * 60 * 60 * 1000

class RunEngineTest {
    private val clock = FakeClock()
    private val store = FakeStore()
    private val site = FakeSite()
    private val control = RunControl()
    private val controller = BatchController(store, clock)
    private val phases = mutableListOf<Pair<String, Long>>()
    private var onPhase: (RunProgress) -> Unit = {}

    private fun account(id: Long, lastLoginAgo: Long? = DAY, enabled: Boolean = true) {
        store.accountList += Account(
            id = id,
            displayName = "Account $id",
            profileName = "p$id",
            lastForceLoginAt = lastLoginAgo?.let { clock.time - it },
            isEnabled = enabled,
            sortOrder = id.toInt(),
        )
    }

    private fun novel(id: Long, accountId: Long, k: Int = 1, chapter: Int = 10, enabled: Boolean = true) {
        store.novelList += Novel(
            id = id,
            accountId = accountId,
            title = "Novel $id",
            novelSlug = "novel$id",
            lastVisitedChapterUrl = chapterUrl("novel$id", chapter),
            lastVisitedChapterNumber = chapter,
            chaptersToUnlockPerRun = k,
            isEnabled = enabled,
        )
    }

    private fun engine() = RunEngine(
        store = store,
        sessions = SessionFactory { FakeSession(site, it) },
        clock = clock,
        settings = { RunSettings() },
        control = control,
        progress = { phases += it.phase to clock.time; onPhase(it) },
        random = Random(7),
    )

    private suspend fun start(scope: RunScope = RunScope.All, trigger: RunTrigger = RunTrigger.MANUAL): Long =
        (controller.start(scope, trigger) as StartResult.Ready).batchId

    private fun saved(id: Long) = store.novelNow(id).lastVisitedChapterNumber

    private fun waits(phase: String): List<Long> = phases.indices
        .filter { phases[it].first == phase }
        .map { phases[it + 1].second - phases[it].second }

    @Test
    fun runsEveryNovelExactlyItsQuota() = runTest {
        account(1)
        account(2)
        novel(1, 1, k = 2)
        novel(2, 1, k = 1)
        novel(3, 2, k = 2)

        val outcome = engine().run(start())

        assertTrue(outcome is RunOutcome.Completed)
        assertEquals(12, saved(1))
        assertEquals(11, saved(2))
        assertEquals(12, saved(3))
        assertEquals(
            listOf(
                chapterUrl("novel1", 11), chapterUrl("novel1", 12), chapterUrl("novel2", 11),
                chapterUrl("novel3", 11), chapterUrl("novel3", 12),
            ),
            site.verified,
        )
        assertEquals(listOf(1L, 2L), site.checkIns)
        assertTrue(site.logins.isEmpty())
        assertEquals(1, site.maxOpenSessions)
        assertEquals(0, site.openSessions)
        assertTrue(store.queue.all { it.status == QueueStatus.COMPLETED && it.completedChapters == it.targetChapters })
        assertEquals(BatchStatus.COMPLETED, store.batches.single().status)
    }

    @Test
    fun delaysStayInsideTheirRanges() = runTest {
        account(1)
        novel(1, 1, k = 4)
        novel(2, 1, k = 1)
        novel(3, 1, k = 1)

        engine().run(start())

        val intra = waits("Waiting before the next chapter")
        val inter = waits("Waiting before the next novel")
        assertEquals(3, intra.size)
        assertEquals(2, inter.size)
        // The settle pause and nothing else separates these reports from the chapter delay.
        assertTrue(intra.toString(), intra.all { it in 5_000L..15_000L })
        assertTrue(inter.toString(), inter.all { it in 20_000L..120_000L })
    }

    @Test
    fun errorStopsTheRunAndResumeSkipsFinishedNovels() = runTest {
        account(1)
        novel(1, 1)
        novel(2, 1)
        novel(3, 1)
        novel(4, 1)
        site.failVerifyOn = chapterUrl("novel3", 11)
        val batchId = start()

        val outcome = engine().run(batchId)

        assertTrue(outcome is RunOutcome.Failed)
        val report = (outcome as RunOutcome.Failed).report
        assertEquals(FailureCategory.HYDRATION_TIMEOUT, report.category)
        assertEquals(0, report.completedChapters)
        assertEquals("console line", report.diagnostics.consoleMessages.single())
        assertEquals(chapterUrl("novel3", 10), report.diagnostics.currentUrl)
        assertEquals(10, saved(3))
        assertEquals(10, saved(4))
        assertEquals(NovelStatus.ERROR, store.novelNow(3).status)
        assertEquals(QueueStatus.FAILED, store.itemFor(3).status)
        assertEquals(QueueStatus.PENDING, store.itemFor(4).status)
        assertEquals(BatchStatus.PAUSED_ERROR, store.batches.single().status)
        assertTrue(controller.start(RunScope.All, RunTrigger.MANUAL) is StartResult.Blocked)
        assertTrue(controller.start(RunScope.SingleNovel(1), RunTrigger.NOVEL) is StartResult.Blocked)

        site.failVerifyOn = null
        site.verified.clear()
        site.opened.clear()
        assertEquals(batchId, controller.resume())
        assertTrue(engine().run(batchId) is RunOutcome.Completed)

        assertEquals(listOf(chapterUrl("novel3", 11), chapterUrl("novel4", 11)), site.verified)
        assertEquals(listOf(chapterUrl("novel3", 10), chapterUrl("novel4", 10)), site.opened)
        assertEquals(listOf(11, 11, 11, 11), (1L..4L).map { saved(it) })
    }

    @Test
    fun failurePartWayThroughKeepsTheCountAlreadyMade() = runTest {
        account(1)
        novel(1, 1, k = 3)
        site.failVerifyOn = chapterUrl("novel1", 12)
        val batchId = start()

        engine().run(batchId)
        assertEquals(11, saved(1))
        assertEquals(1, store.itemFor(1).completedChapters)

        site.failVerifyOn = null
        controller.resume()
        engine().run(batchId)

        assertEquals(13, saved(1))
        assertEquals(
            listOf(chapterUrl("novel1", 11), chapterUrl("novel1", 12), chapterUrl("novel1", 13)),
            site.verified,
        )
    }

    @Test
    fun caughtUpIsQuietAndTheRunContinues() = runTest {
        account(1)
        novel(1, 1, k = 3)
        novel(2, 1, k = 1, chapter = 5)
        site.chapterCount = 11

        val outcome = engine().run(start())

        assertTrue(outcome is RunOutcome.Completed)
        assertEquals(11, saved(1))
        assertEquals(NovelStatus.CAUGHT_UP, store.novelNow(1).status)
        assertEquals(QueueStatus.CAUGHT_UP, store.itemFor(1).status)
        assertEquals(6, saved(2))
        assertTrue(store.errors.isEmpty())
    }

    @Test
    fun beingKilledLeavesTheRunResumableWithoutRepeatingChapters() = runTest {
        account(1)
        novel(1, 1, k = 3)
        site.hangOn = chapterUrl("novel1", 12)
        val batchId = start()

        val job = launch { engine().run(batchId) }
        site.hanging.await()
        job.cancelAndJoin()

        assertEquals(BatchStatus.RUNNING, store.batches.single().status)
        assertEquals(11, saved(1))
        assertEquals(1, store.itemFor(1).completedChapters)
        assertEquals(0, site.openSessions)

        site.hangOn = null
        controller.resume()
        engine().run(batchId)
        assertEquals(13, saved(1))
        assertEquals(3, store.itemFor(1).completedChapters)
    }

    @Test
    fun stopLeavesTheRunPaused() = runTest {
        account(1)
        novel(1, 1)
        site.hangOn = chapterUrl("novel1", 11)
        val batchId = start()

        val job = launch { engine().run(batchId) }
        site.hanging.await()
        control.stopRequested = true
        job.cancelAndJoin()

        assertEquals(BatchStatus.PAUSED_USER, store.batches.single().status)
        assertEquals(10, saved(1))
        assertTrue(store.errors.isEmpty())
    }

    @Test
    fun aTimeoutInsideTheBrowserCountsAsAnError() = runTest {
        account(1)
        novel(1, 1)
        site.beforeVerifyReturns = { withTimeout(1) { delay(1_000) } }

        val outcome = engine().run(start())

        assertTrue(outcome is RunOutcome.Failed)
        assertEquals(BatchStatus.PAUSED_ERROR, store.batches.single().status)
        assertEquals(10, saved(1))
    }

    @Test
    fun pauseStopsAtTheNextSafePoint() = runTest {
        account(1)
        novel(1, 1, k = 3)
        novel(2, 1)
        onPhase = { if (it.phase == "Chapter unlocked") control.pauseRequested = true }
        val batchId = start()

        val outcome = engine().run(batchId)

        assertTrue(outcome is RunOutcome.Paused)
        assertEquals(11, saved(1))
        assertEquals(QueueStatus.IN_PROGRESS, store.itemFor(1).status)
        assertEquals(10, saved(2))

        onPhase = {}
        control.pauseRequested = false
        controller.resume()
        engine().run(batchId)
        assertEquals(13, saved(1))
        assertEquals(11, saved(2))
    }

    @Test
    fun signsInAgainWhenNeverDoneOrTenDaysOld() = runTest {
        account(1, lastLoginAgo = null)
        account(2, lastLoginAgo = 10 * DAY)
        account(3, lastLoginAgo = 9 * DAY)
        novel(1, 1)
        novel(2, 2)
        novel(3, 3)

        engine().run(start())

        assertEquals(listOf(1L, 2L), site.logins)
        assertTrue(store.accountNow(1).lastForceLoginAt!! >= store.batches.single().createdAt)
    }

    @Test
    fun signsInAgainWhenTheSessionWasLost() = runTest {
        account(1)
        novel(1, 1)
        novel(2, 1)
        onPhase = { if (it.phase == "Chapter unlocked" && it.itemIndex == 1) site.signedOut += 1L }

        engine().run(start())

        assertEquals(listOf(1L), site.logins)
        assertEquals(listOf(1L), site.checkIns)
    }

    @Test
    fun missingCredentialsStopWithoutBlamingTheNovel() = runTest {
        account(1, lastLoginAgo = null)
        novel(1, 1)
        store.noCredentials += 1L

        val outcome = engine().run(start()) as RunOutcome.Failed

        assertEquals(FailureCategory.MISSING_CREDENTIALS, outcome.report.category)
        assertEquals(NovelStatus.IDLE, store.novelNow(1).status)
        assertTrue(site.verified.isEmpty())
        assertTrue(site.checkIns.isEmpty())
    }

    @Test
    fun aCaptchaDuringSignInDoesNotCountAsSignedIn() = runTest {
        account(1, lastLoginAgo = null)
        novel(1, 1)
        site.loginFailure = RunFailure(FailureCategory.CAPTCHA, "Solve it")

        val outcome = engine().run(start()) as RunOutcome.Failed

        assertEquals(FailureCategory.CAPTCHA, outcome.report.category)
        assertNull(store.accountNow(1).lastForceLoginAt)
        assertTrue(site.verified.isEmpty())
    }

    @Test
    fun checkInRunsOncePerRunAndAgainAfterTheDailyReset() = runTest {
        account(1)
        novel(1, 1, k = 2)
        site.failVerifyOn = chapterUrl("novel1", 12)
        val batchId = start()
        engine().run(batchId)
        assertEquals(1, site.checkIns.size)

        controller.resume()
        engine().run(batchId)
        assertEquals(1, site.checkIns.size)

        clock.time += DAY
        controller.resume()
        engine().run(batchId)
        assertEquals(2, site.checkIns.size)
    }

    @Test
    fun switchedOffEntriesAreNotQueuedUnlessAskedForByName() = runTest {
        account(1)
        account(2, enabled = false)
        novel(1, 1)
        novel(2, 1, enabled = false)
        novel(3, 2)

        assertEquals(listOf(1L), RunPlanner.plan(RunScope.All, store.accountList, store.novelList).map { it.novelId })
        engine().run(start(RunScope.SingleNovel(2), RunTrigger.NOVEL))
        assertEquals(11, saved(2))
        engine().run(start(RunScope.SingleAccount(2), RunTrigger.ACCOUNT))
        assertEquals(11, saved(3))
        assertEquals(10, saved(1))
    }

    @Test
    fun novelsRemovedOrMovedAfterQueueingAreSkipped() = runTest {
        account(1)
        account(2)
        novel(1, 1)
        novel(2, 1)
        novel(3, 1)
        val batchId = start()
        store.novelList.removeAll { it.id == 1L }
        store.novelList[0] = store.novelList[0].copy(accountId = 2)

        assertTrue(engine().run(batchId) is RunOutcome.Completed)

        assertEquals(listOf(chapterUrl("novel3", 11)), site.verified)
        assertEquals(QueueStatus.SKIPPED, store.itemFor(1).status)
        assertEquals(QueueStatus.SKIPPED, store.itemFor(2).status)
    }

    @Test
    fun anEditMadeDuringTheRunIsNotOverwritten() = runTest {
        account(1)
        novel(1, 1, k = 3)
        site.beforeVerifyReturns = {
            store.novelList[0] = store.novelList[0].copy(
                lastVisitedChapterUrl = chapterUrl("novel1", 50),
                lastVisitedChapterNumber = 50,
            )
        }

        assertTrue(engine().run(start()) is RunOutcome.Completed)

        assertEquals(50, saved(1))
        assertEquals(1, site.verified.size)
        assertEquals(QueueStatus.SKIPPED, store.itemFor(1).status)
    }

    @Test
    fun aLinkThatGoesBackwardsOrElsewhereIsRefused() = runTest {
        account(1)
        novel(1, 1)
        val badLinks = listOf(
            chapterUrl("novel1", 9),
            chapterUrl("novel1", 10),
            chapterUrl("other", 11),
            "https://example.com/novel/novel1/novel1-chapter-11",
        )
        var batchId = 0L
        badLinks.forEachIndexed { i, link ->
            site.nextOverride = { NextChapterResult.Found(link, "fake") }
            batchId = if (i == 0) start() else controller.resume()!!
            val outcome = engine().run(batchId) as RunOutcome.Failed
            assertEquals(link, FailureCategory.NAVIGATION_NOT_DETECTED, outcome.report.category)
        }
        assertTrue(site.verified.isEmpty())
        assertEquals(10, saved(1))
    }

    @Test
    fun missingNavigationIsAnError() = runTest {
        account(1)
        novel(1, 1)
        site.nextOverride = { NextChapterResult.NoNavigation(FailureDiagnostics(pageTitle = "Odd page")) }

        val outcome = engine().run(start()) as RunOutcome.Failed

        assertEquals(FailureCategory.NAVIGATION_NOT_DETECTED, outcome.report.category)
        assertEquals("Odd page", outcome.report.diagnostics.pageTitle)
    }

    @Test
    fun discardingClearsTheWayForAFreshRun() = runTest {
        account(1)
        novel(1, 1)
        site.failVerifyOn = chapterUrl("novel1", 11)
        engine().run(start())

        assertTrue(controller.discard())
        assertEquals(BatchStatus.DISCARDED, store.batches.single().status)
        assertTrue(controller.start(RunScope.All, RunTrigger.MANUAL) is StartResult.Ready)
    }

    @Test
    fun buttonNextWaitsBeforeClickingAndFlagsTheNavigation() = runTest {
        account(1)
        novel(1, 1, k = 2)
        site.nextOverride = { NextChapterResult.NextButton }

        val outcome = engine().run(start())

        assertTrue(outcome is RunOutcome.Completed)
        assertEquals(12, saved(1))
        assertEquals(listOf(chapterUrl("novel1", 11), chapterUrl("novel1", 12)), site.buttonClicks)
        assertTrue(site.navigatedLoads.isEmpty())
    }

    @Test
    fun pauseBeforeButtonNextDoesNotClickNextChapter() = runTest {
        account(1)
        novel(1, 1, k = 2)
        site.nextOverride = { NextChapterResult.NextButton }
        onPhase = { if (it.phase == "Waiting before the next chapter") control.pauseRequested = true }

        val outcome = engine().run(start())

        assertTrue(outcome is RunOutcome.Paused)
        assertEquals(11, saved(1))
        assertEquals(listOf(chapterUrl("novel1", 11)), site.buttonClicks)
    }

    @Test
    fun unknownLoginStatusBetweenNovelsDoesNotTriggerForceLogin() = runTest {
        account(1)
        novel(1, 1)
        novel(2, 1)
        onPhase = { if (it.phase == "Chapter unlocked" && it.itemIndex == 1) site.unknownLogin += 1L }

        val outcome = engine().run(start())

        assertTrue(outcome is RunOutcome.Completed)
        assertTrue(site.logins.isEmpty())
        assertEquals(11, saved(1))
        assertEquals(11, saved(2))
    }
}
