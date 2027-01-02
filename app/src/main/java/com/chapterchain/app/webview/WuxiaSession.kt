package com.chapterchain.app.webview

import android.os.SystemClock
import com.chapterchain.app.domain.Account
import com.chapterchain.app.domain.AccountSession
import com.chapterchain.app.domain.ChapterUrls
import com.chapterchain.app.domain.Credentials
import com.chapterchain.app.domain.FailureCategory
import com.chapterchain.app.domain.FailureDiagnostics
import com.chapterchain.app.domain.LoginStatus
import com.chapterchain.app.domain.NextChapterResult
import com.chapterchain.app.domain.RunFailure
import com.chapterchain.app.domain.RunSettings
import com.chapterchain.app.domain.SessionFactory
import com.chapterchain.app.domain.VerifiedChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

class WuxiaSessionFactory(
    private val host: HiddenWebViewHost,
    private val profiles: ProfileManager,
    private val probeSource: () -> String,
) : SessionFactory {
    override suspend fun open(account: Account): AccountSession = withContext(Dispatchers.Main) {
        val source = probeSource()
        val hosted = host.open(account.profileName)
        WuxiaSession(account, hosted, PageController(hosted.webView, source), profiles)
    }
}

/** One account's hidden browser for the length of its turn. */
class WuxiaSession(
    private val account: Account,
    private val hosted: HiddenWebViewHost.Hosted,
    private val page: PageController,
    private val profiles: ProfileManager,
) : AccountSession {

    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    private fun now(): Long = SystemClock.elapsedRealtime()

    // ------------------------------------------------------------------ sign-in

    override suspend fun loginStatus(): LoginStatus = onMain {
        if (page.host != SITE_HOST) goTo(HOME)
        when (awaitLoginState()) {
            "in" -> LoginStatus.IN
            "out" -> LoginStatus.OUT
            else -> LoginStatus.UNKNOWN
        }
    }

    override suspend fun forceLogin(credentials: Credentials) = onMain {
        page.secrets = listOf(credentials.password, credentials.email)
        profiles.wipe(account.profileName)
        goTo(HOME)
        page.probe("clearStorage()")
        goTo(HOME)
        openLoginForm()
        submit(credentials)
        confirmSignedIn()
    }

    private suspend fun openLoginForm() {
        val deadline = now() + LOGIN_FORM_TIMEOUT
        while (now() < deadline) {
            failOnChallenge()
            failOnLoadError()
            if (page.host == IDENTITY_HOST) return
            val state = page.probe("startLogin()")?.string("state")
            delay(if (state == "clicked") 3_000 else 1_000)
        }
        throw failure(FailureCategory.LOGIN_FAILED, "Could not get from the home page to the sign-in form.")
    }

    private suspend fun submit(credentials: Credentials) {
        val call = "fillLogin(${jsString(credentials.email)}, ${jsString(credentials.password)})"
        val deadline = now() + SUBMIT_TIMEOUT
        while (now() < deadline) {
            failOnChallenge()
            failOnLoadError()
            when (page.probe(call)?.string("state")) {
                "submitted" -> return
                "wrong_host" -> throw failure(
                    FailureCategory.LOGIN_FAILED,
                    "The form was not on $IDENTITY_HOST, so the password was not entered.",
                )
                else -> delay(1_000)
            }
        }
        throw failure(FailureCategory.LOGIN_FAILED, "The email and password fields did not appear.")
    }

    private suspend fun confirmSignedIn() {
        val deadline = now() + CONFIRM_TIMEOUT
        while (now() < deadline) {
            delay(1_500)
            failOnChallenge()
            failOnLoadError()
            if (page.host == IDENTITY_HOST) {
                val problem = page.probe("loginProblem()") ?: continue
                when (problem.string("kind")) {
                    "two_factor" -> throw failure(
                        FailureCategory.TWO_FACTOR,
                        "Wuxiaworld asked for a two-factor code. Sign in once in this account's browser.",
                    )
                    "invalid_credentials" -> throw failure(
                        FailureCategory.INVALID_CREDENTIALS,
                        problem.string("message") ?: "The email or password was rejected.",
                    )
                }
            } else if (page.probe("loginState()")?.string("state") == "in") {
                // Check that the session survives a fresh page before counting it.
                goTo(HOME)
                if (awaitLoginState() == "in") return
                break
            }
        }
        throw failure(FailureCategory.LOGIN_FAILED, "The session was not confirmed on $SITE_HOST.")
    }

    /** "in", "out" or "unknown". "out" has to persist, since the site restores sessions after loading. */
    private suspend fun awaitLoginState(): String {
        var outSince: Long? = null
        val deadline = now() + LOGIN_STATE_TIMEOUT
        while (now() < deadline) {
            failOnChallenge()
            failOnLoadError()
            when (page.probe("loginState()")?.string("state")) {
                "in" -> return "in"
                "out" -> {
                    val since = outSince ?: now().also { outSince = it }
                    if (now() - since >= OUT_STABLE) return "out"
                }
                else -> outSince = null
            }
            delay(500)
        }
        return "unknown"
    }

    // ------------------------------------------------------------------ check-in and chapters

    override suspend fun dailyCheckIn(pauseMillis: Long, sleep: suspend (Long) -> Unit) = onMain {
        goTo(HOME)
        sleep(CHECK_IN_SETTLE)
        // The check-in prompt sometimes only registers on a second load.
        val reloaded = page.reload(PAGE_TIMEOUT)
        failOnChallenge(HOME)
        failOnLoadError(HOME)
        if (!reloaded && page.probe("pageInfo()")?.string("readyState").let { it == null || it == "loading" }) {
            throw RunFailure(FailureCategory.NETWORK, "The home page did not reload in time for daily check-in.", diagnostics(HOME))
        }
        sleep(pauseMillis)
    }

    override suspend fun openSavedChapter(url: String) = onMain { goTo(url) }

    override suspend fun findNextChapter(novelSlug: String): NextChapterResult = onMain {
        var noneSince: Long? = null
        val deadline = now() + FIND_TIMEOUT
        while (now() < deadline) {
            failOnChallenge()
            failOnLoadError()
            val result = page.probe("findNext(${jsString(novelSlug)})")
            when (result?.string("status")) {
                "found" -> {
                    val url = result.string("url")
                    if (url != null) return@onMain NextChapterResult.Found(url, result.string("via").orEmpty())
                }
                "none" -> {
                    val since = noneSince ?: now().also { noneSince = it }
                    if (now() - since >= NONE_STABLE) return@onMain NextChapterResult.CaughtUp
                }
                "button" -> return@onMain NextChapterResult.NextButton
                else -> noneSince = null
            }
            delay(500)
        }
        NextChapterResult.NoNavigation(diagnostics())
    }

    override suspend fun clickNextButton(novelSlug: String): String = onMain {
        val found = followNextButton(novelSlug)
            ?: throw failure(
                FailureCategory.NAVIGATION_NOT_DETECTED,
                "Clicking Next did not navigate to a new chapter.",
            )
        found.url
    }

    /** For a "Next" button with no link: click it and read the address it leads to. */
    private suspend fun followNextButton(novelSlug: String): NextChapterResult.Found? {
        val before = page.url
        if (page.probe("clickNext()")?.boolean("clicked") != true) return null
        repeat(20) {
            delay(500)
            val after = ChapterUrls.parse(page.url)
            if (after != null && after.novelSlug.equals(novelSlug, ignoreCase = true) &&
                !ChapterUrls.isSameChapter(after.url, before)
            ) {
                return NextChapterResult.Found(after.url, "next-button")
            }
        }
        return null
    }

    override suspend fun openAndVerify(
        url: String,
        novelSlug: String,
        settings: RunSettings,
        alreadyNavigated: Boolean,
    ): VerifiedChapter =
        onMain {
            val ref = ChapterUrls.parse(url)
                ?: throw failure(FailureCategory.NAVIGATION_NOT_DETECTED, "Not a chapter link: $url")
            // A click changes the address without loading a new document, so the previous chapter's
            // text and metadata can still be on screen. Let the click's own requests finish, then load
            // the chapter afresh before trusting anything on the page.
            if (alreadyNavigated) delay(CLICK_SETTLE)
            val timeout = settings.hydrationTimeoutSeconds * 1_000L
            val deadline = now() + timeout
            val expectedPath = "/novel/${ref.novelSlug}/${ref.chapterSlug}".lowercase()

            page.load(ref.url, timeout)
            failOnChallenge(ref.url)
            failOnLoadError(ref.url)

            var report = awaitChapter(ref.url, expectedPath, settings, deadline)
            if (report == null) {
                val last = page.probe("snapshot(${waiterConfig(expectedPath, settings, timeout)})")
                report = last?.let {
                    JsonObject(it + ("ready" to JsonPrimitive(false)) + ("timedOut" to JsonPrimitive(true)))
                }
            }
            if (report?.boolean("ready") != true || !ChapterUrls.isSameChapter(report.string("url"), ref.url)) {
                throw RunFailure(
                    FailureCategory.HYDRATION_TIMEOUT,
                    explain(report, settings.hydrationTimeoutSeconds),
                    diagnostics(targetUrl = ref.url, hydrationJson = report?.toString()),
                )
            }

            val info = page.probe("chapterInfo()")
            val title = info?.string("title")
            VerifiedChapter(
                url = ref.url,
                title = title ?: ChapterUrls.chapterTitleFromSlug(ref.chapterSlug),
                number = ChapterUrls.chapterNumber(ref.chapterSlug) ?: ChapterUrls.numberFromTitle(title),
                novelTitle = info?.string("novelTitle"),
            )
        }

    /**
     * Runs the in-page waiter until it reports. The site may reload itself after an automatic unlock,
     * so the waiter is restarted on every new document, and ticked from here in case page timers lag.
     */
    private suspend fun awaitChapter(
        url: String,
        expectedPath: String,
        settings: RunSettings,
        deadline: Long,
    ): JsonObject? {
        val token = UUID.randomUUID().toString()
        val answer = page.bridge.expect(token)
        try {
            var document = -1
            while (now() <= deadline + WAITER_GRACE) {
                if (page.loadCount != document) {
                    document = page.loadCount
                    val left = (deadline - now()).coerceAtLeast(1_000L)
                    page.probe("startWaiter(${jsString(token)}, ${waiterConfig(expectedPath, settings, left)})")
                } else if (page.probe("tick()")?.boolean("waiting") != true && !answer.isCompleted) {
                    document = -1
                }
                val json = withTimeoutOrNull(250) { answer.await() }
                if (json != null) return runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()
                failOnChallenge(url)
                failOnLoadError(url)
            }
            return null
        } finally {
            page.bridge.forget(token)
        }
    }

    private fun waiterConfig(expectedPath: String, settings: RunSettings, timeoutMillis: Long): String =
        buildJsonObject {
            put("expectedPath", expectedPath)
            put("minWords", settings.minChapterWords)
            put("stableMs", WAITER_STABLE)
            put("timeoutMs", timeoutMillis)
        }.toString()

    private fun explain(report: JsonObject?, seconds: Int): String {
        val reasons = (report?.get("reasons") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content }
            .map { REASONS[it] ?: it }
        val lead = "The chapter was not confirmed as unlocked within $seconds s"
        return if (reasons.isEmpty()) "$lead." else "$lead: ${reasons.joinToString(", ")}."
    }

    // ------------------------------------------------------------------ health

    private suspend fun goTo(url: String) {
        val finished = page.load(url, PAGE_TIMEOUT)
        failOnChallenge(url)
        failOnLoadError(url)
        if (!finished && page.probe("pageInfo()")?.string("readyState").let { it == null || it == "loading" }) {
            throw RunFailure(FailureCategory.NETWORK, "The page did not load in time.", diagnostics(url))
        }
    }

    /** Passive checks usually clear on their own. Anything still there afterwards needs a person. */
    private suspend fun failOnChallenge(targetUrl: String? = null) {
        var kind = page.probe("challenge()")?.string("kind") ?: return
        val grace = now() + CHALLENGE_GRACE
        while (now() < grace) {
            delay(1_000)
            kind = page.probe("challenge()")?.string("kind") ?: return
        }
        throw RunFailure(
            if (kind == "cloudflare") FailureCategory.CLOUDFLARE else FailureCategory.CAPTCHA,
            "Open this account's browser, complete the check there, then resume.",
            diagnostics(targetUrl),
        )
    }

    private suspend fun failOnLoadError(targetUrl: String? = null) {
        if (page.rendererGone) {
            throw RunFailure(
                FailureCategory.WEBVIEW_CRASHED,
                "The WebView render process stopped.",
                FailureDiagnostics(targetUrl = targetUrl, consoleMessages = page.consoleMessages()),
            )
        }
        page.mainFrameError?.let { throw RunFailure(FailureCategory.NETWORK, it, diagnostics(targetUrl)) }
        val status = page.httpStatus
        if (status != null && status >= 400) {
            throw RunFailure(FailureCategory.HTTP, "The site answered with HTTP $status.", diagnostics(targetUrl))
        }
    }

    private suspend fun failure(category: FailureCategory, message: String) =
        RunFailure(category, message, diagnostics())

    private suspend fun diagnostics(targetUrl: String? = null, hydrationJson: String? = null): FailureDiagnostics {
        val details = buildList {
            page.httpStatus?.let { add("HTTP status $it") }
            page.mainFrameError?.let { add(it) }
            if (page.rendererGone) add("Render process gone")
        }
        return FailureDiagnostics(
            currentUrl = page.url,
            targetUrl = targetUrl,
            pageTitle = page.title,
            webViewDetails = details.joinToString("\n").ifEmpty { null },
            hydrationJson = hydrationJson ?: page.probe("snapshot({})")?.toString(),
            consoleMessages = page.consoleMessages(),
        )
    }

    override suspend fun describe(): FailureDiagnostics = onMain { diagnostics() }

    override suspend fun close() = onMain { hosted.release() }

    private companion object {
        const val SITE_HOST = "www.wuxiaworld.com"
        const val IDENTITY_HOST = "identity.wuxiaworld.com"
        const val HOME = "https://www.wuxiaworld.com/"

        const val PAGE_TIMEOUT = 45_000L
        const val LOGIN_STATE_TIMEOUT = 20_000L
        const val OUT_STABLE = 3_000L
        const val LOGIN_FORM_TIMEOUT = 45_000L
        const val SUBMIT_TIMEOUT = 30_000L
        const val CONFIRM_TIMEOUT = 60_000L
        const val CHECK_IN_SETTLE = 4_000L
        const val CLICK_SETTLE = 3_000L
        const val FIND_TIMEOUT = 45_000L
        const val NONE_STABLE = 4_000L
        const val CHALLENGE_GRACE = 10_000L
        const val WAITER_STABLE = 1_500L
        const val WAITER_GRACE = 3_000L

        val REASONS = mapOf(
            "wrong_page" to "a different page opened",
            "still_loading" to "the page was still loading",
            "no_content_container" to "no chapter text was found",
            "content_too_short" to "only a short preview of the text",
            "loading_skeleton" to "placeholders were still showing",
            "metadata_not_free" to "the page metadata says it is not fully accessible",
            "state_is_teaser" to "the site marks it as a teaser",
            "lock_marker" to "a lock or purchase prompt is on the page",
            "challenge" to "a verification check is showing",
            "probe_error" to "the page check itself failed",
        )
    }
}
