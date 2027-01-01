package com.chapterchain.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import kotlin.random.Random

class DomainRulesTest {
    @Test
    fun parsesChapterLinksAndCanonicalisesThem() {
        val expected = "https://www.wuxiaworld.com/novel/coiling-dragon/cd-book-1-chapter-12"
        listOf(
            expected,
            "$expected/",
            "$expected?ref=home#top",
            "http://wuxiaworld.com/novel/coiling-dragon/cd-book-1-chapter-12",
            "  www.wuxiaworld.com/novel/coiling-dragon/cd-book-1-chapter-12  ",
        ).forEach { assertEquals(it, expected, ChapterUrls.parse(it)?.url) }
        val ref = ChapterUrls.parse(expected)!!
        assertEquals("coiling-dragon", ref.novelSlug)
        assertEquals("cd-book-1-chapter-12", ref.chapterSlug)
    }

    @Test
    fun rejectsAnythingThatIsNotAChapter() {
        listOf(
            null,
            "",
            "https://www.wuxiaworld.com/",
            "https://www.wuxiaworld.com/novel/coiling-dragon",
            "https://www.wuxiaworld.com/novel/a/b/c",
            "https://www.wuxiaworld.com.evil.example/novel/a/b",
            "https://evil.example/novel/a/b",
            "https://user@www.wuxiaworld.com/novel/a/b",
            "https://www.wuxiaworld.com:8443/novel/a/b",
            "ftp://www.wuxiaworld.com/novel/a/b",
            "https://www.wuxiaworld.com/novel/a/b c",
            "https://www.wuxiaworld.com/novel/../b",
        ).forEach { assertNull(it, ChapterUrls.parse(it)) }
    }

    @Test
    fun readsChapterNumbers() {
        assertEquals(12, ChapterUrls.chapterNumber("cd-book-1-chapter-12"))
        assertEquals(7, ChapterUrls.chapterNumber("rmji-chapter-7-the-pill"))
        assertEquals(45, ChapterUrls.chapterNumber("issth-ch45"))
        assertEquals(3, ChapterUrls.chapterNumber("side-story-3"))
        assertNull(ChapterUrls.chapterNumber("prologue"))
        assertEquals("Coiling Dragon", ChapterUrls.titleFromSlug("coiling-dragon"))
        assertEquals("Chapter 12", ChapterUrls.chapterTitleFromSlug("x-chapter-12"))
    }

    @Test
    fun spotsALinkThatGoesBackwards() {
        fun earlier(a: String, b: String) =
            ChapterUrls.isEarlierInSameSeries(chapterUrlOf(a), chapterUrlOf(b))
        assertTrue(earlier("x-chapter-11", "x-chapter-12"))
        assertTrue(earlier("x-chapter-12", "x-chapter-12"))
        assertFalse(earlier("x-chapter-13", "x-chapter-12"))
        assertFalse(earlier("x-book-2-chapter-1", "x-book-1-chapter-120"))
        assertFalse(earlier("x-chapter-12-2", "x-chapter-12"))
        assertFalse(earlier("epilogue", "x-chapter-12"))
    }

    private fun chapterUrlOf(slug: String) = "https://www.wuxiaworld.com/novel/x/$slug"

    @Test
    fun interNovelDelayCanNeverExceedTwoMinutes() {
        val wild = RunSettings(interDelay = DelayRange(500, 900), intraDelay = DelayRange(30, 2))
        val safe = wild.sanitized()
        assertEquals(DelayRange(120, 120), safe.interDelay)
        assertEquals(DelayRange(30, 30), safe.intraDelay)
        assertTrue(wild.validationErrors().any { "120" in it })
        assertTrue(RunSettings().validationErrors().isEmpty())
        assertEquals(RunSettings(), RunSettings().sanitized())
        repeat(500) {
            assertTrue(safe.interDelay.pickMillis(Random(it)) <= 120_000L)
            assertTrue(RunSettings().interDelay.pickMillis(Random(it)) in 20_000L..120_000L)
        }
    }

    @Test
    fun timerRunsForTwentyFourHoursFromTheLastFullRun() {
        val day = ScheduleMath.CYCLE_MILLIS
        assertNull(ScheduleMath.remainingMillis(null, 5))
        assertFalse(ScheduleMath.isDue(null, Long.MAX_VALUE))
        assertEquals(day - 10, ScheduleMath.remainingMillis(100, 110))
        assertTrue(ScheduleMath.isDue(100, 100 + day))
        assertEquals("23h 59m 59s", ScheduleMath.formatCountdown(day - 1_000))
        assertEquals("00h 00m 00s", ScheduleMath.formatCountdown(-5))
    }

    @Test
    fun automaticStartsRespectTheSwitchThePauseAndUnfinishedRuns() {
        val due = 100 + ScheduleMath.CYCLE_MILLIS
        fun action(auto: Boolean = true, paused: Boolean = false, batch: BatchStatus? = null, now: Long = due) =
            ScheduleMath.autoAction(auto, paused, batch, 100, now)
        assertEquals(AutoAction.START, action())
        assertEquals(AutoAction.NONE, action(auto = false))
        assertEquals(AutoAction.NONE, action(paused = true))
        assertEquals(AutoAction.NONE, action(now = due - 1))
        assertEquals(AutoAction.NONE, action(batch = BatchStatus.PAUSED_ERROR))
        assertEquals(AutoAction.NONE, action(batch = BatchStatus.PAUSED_USER))
        assertEquals(AutoAction.RESUME_INTERRUPTED, action(batch = BatchStatus.RUNNING, now = 101))
        assertEquals(AutoAction.START, action(batch = BatchStatus.COMPLETED))
        assertEquals(AutoAction.NONE, ScheduleMath.autoAction(true, false, null, null, due))
    }

    @Test
    fun logsNeverContainSecrets() {
        val raw = """
            login for reader@example.com failed with hunter2-password
            https://identity.wuxiaworld.com/connect/authorize?client_id=wuxiaworld_spa&state=abc123&code_challenge=zzz
            Authorization: Bearer abcdefghijklmnop
            {"access_token":"qqq.www.eee","password":"p w"}
            eyJhbGciOiJSUzI1.eyJzdWIiOiIx.c2lnbmF0dXJl
        """.trimIndent()
        val clean = Redaction.scrub(raw, secrets = listOf("hunter2-password"))
        listOf("reader@example.com", "hunter2", "abc123", "zzz", "abcdefghijklmnop", "qqq.www", "p w", "eyJ")
            .forEach { assertFalse("$it in $clean", it in clean) }
        assertTrue("client_id=wuxiaworld_spa" in clean)
        val chapter = "https://www.wuxiaworld.com/novel/a/a-chapter-1"
        assertEquals(chapter, Redaction.scrub(chapter))
    }

    @Test
    fun diagnosticLogCarriesEverythingNeeded() {
        val report = ErrorReport(
            timestamp = 1_800_000_000_000L,
            category = FailureCategory.HYDRATION_TIMEOUT,
            message = "Timed out for me@example.com",
            accountName = "Main",
            novelTitle = "Coiling Dragon",
            batchId = 4,
            completedChapters = 1,
            targetChapters = 3,
            diagnostics = FailureDiagnostics(
                currentUrl = "https://www.wuxiaworld.com/novel/a/a-chapter-1",
                targetUrl = "https://www.wuxiaworld.com/novel/a/a-chapter-2",
                webViewDetails = "HTTP 503",
                hydrationJson = """{"ready":false,"paragraphs":2}""",
                consoleMessages = listOf("E: boom"),
            ),
            stackTrace = "java.lang.Exception: x\n\tat y",
        )
        val text = DiagnosticFormatter.format(report, DeviceDetails("1.0.0", "Pixel", "15", "140.0"), ZoneOffset.UTC)
        listOf(
            "2027-01-15T08:00:00Z", "1.0.0", "Main", "Coiling Dragon", "1/3 chapters", "HTTP 503",
            "\"paragraphs\": 2", "E: boom", "java.lang.Exception: x", "a-chapter-2", "[email]",
        ).forEach { assertTrue("$it missing from\n$text", it in text) }
        assertFalse("me@example.com" in text)
        assertNotNull(text)
    }

    @Test
    fun userAgentLooksLikeMobileChrome() {
        val webView = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UD1A; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/140.0.0.0 Mobile Safari/537.36"
        assertEquals(
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UD1A) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36",
            UserAgents.mobileChrome(webView),
        )
    }
}
