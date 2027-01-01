package com.chapterchain.app.webview

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.chapterchain.app.domain.Redaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlin.coroutines.resume

fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

/** A JavaScript string literal for [value]. */
fun jsString(value: String): String = JsonPrimitive(value).toString()

/**
 * Coroutine access to one hidden WebView: navigation, script calls, and what went wrong.
 * Every method must be called on the main thread.
 */
class PageController(private val webView: WebView, private val probeSource: String) {

    private data class Navigation(val started: Int = 0, val finished: Int = 0)

    private val navigation = MutableStateFlow(Navigation())
    private val console = ArrayDeque<String>()
    private var requested: String? = null
    private var httpError: Pair<String, Int>? = null

    val bridge = WaiterBridge()

    /** Strings, such as the password in use, to strip from captured console output. */
    var secrets: List<String> = emptyList()

    var mainFrameError: String? = null
        private set

    var rendererGone = false
        private set

    /** Goes up each time a new document starts loading, including reloads the site does itself. */
    val loadCount: Int get() = navigation.value.started

    val url: String? get() = if (rendererGone) null else webView.url

    val title: String? get() = if (rendererGone) null else webView.title

    val host: String? get() = url?.let { Uri.parse(it).host?.lowercase() }

    /** The HTTP status of the current page, if it was an error. */
    val httpStatus: Int? get() = httpError?.takeIf { it.first == url }?.second

    init {
        webView.addJavascriptInterface(bridge, WaiterBridge.NAME)
        webView.webViewClient = Client()
        webView.webChromeClient = Chrome()
    }

    fun consoleMessages(): List<String> = console.toList()

    /** Returns false if the new document did not finish loading in time. Errors are kept, not thrown. */
    suspend fun load(address: String, timeoutMillis: Long): Boolean {
        requested = address
        return navigate(timeoutMillis) { webView.loadUrl(address) }
    }

    suspend fun reload(timeoutMillis: Long): Boolean = navigate(timeoutMillis) { webView.reload() }

    private suspend fun navigate(timeoutMillis: Long, start: () -> Unit): Boolean {
        if (rendererGone) return false
        webView.stopLoading()
        mainFrameError = null
        httpError = null
        val before = navigation.value.started
        start()
        return withTimeoutOrNull(timeoutMillis) {
            navigation.first { it.started > before && it.finished == it.started }
            true
        } ?: false
    }

    /** The script's value as JSON text, or null if the page did not answer. */
    private suspend fun evaluate(script: String): String? {
        if (rendererGone) return null
        return withTimeoutOrNull(EVALUATE_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                webView.evaluateJavascript(script) { result ->
                    if (continuation.isActive) continuation.resume(result)
                }
            }
        }
    }

    /** Calls window.__cc.[call], first putting the probe into the current document if it is missing. */
    suspend fun probe(call: String): JsonObject? {
        if (evaluate("!!(window.__cc && window.__cc.version === $PROBE_VERSION)") != "true") {
            evaluate(probeSource)
        }
        val raw = evaluate("(function(){try{return window.__cc.$call;}catch(e){return {error:String(e)};}})()")
            ?: return null
        return runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    }

    private fun note(text: String) {
        console.addLast(Redaction.scrub(text, secrets).take(MAX_LINE))
        while (console.size > MAX_LINES) console.removeFirst()
    }

    private inner class Client : WebViewClient() {
        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            navigation.update { it.copy(started = it.started + 1) }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            navigation.update { it.copy(finished = it.started) }
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val target = request.url
            val host = target.host.orEmpty().lowercase()
            // The background browser never leaves the site.
            val allowed = target.scheme == "https" && (host == "wuxiaworld.com" || host.endsWith(".wuxiaworld.com"))
            if (!allowed) note("Blocked navigation to ${target.scheme}://$host")
            return !allowed
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) {
                mainFrameError = "Net error ${error.errorCode}: ${error.description}"
                note("$mainFrameError at ${request.url}")
            }
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            if (request.isForMainFrame) {
                httpError = request.url.toString() to errorResponse.statusCode
                note("HTTP ${errorResponse.statusCode} at ${request.url}")
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            note("SSL error ${error.primaryError} at ${error.url}")
            val errHost = runCatching { Uri.parse(error.url).host.orEmpty().lowercase() }.getOrDefault("")
            if (error.url == requested || errHost == "wuxiaworld.com" || errHost.endsWith(".wuxiaworld.com")) {
                mainFrameError = "SSL certificate error ${error.primaryError} at ${error.url}"
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            rendererGone = true
            navigation.update { it.copy(started = it.started + 1, finished = it.started + 1) }
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            val level = consoleMessage.messageLevel()
            if (level == ConsoleMessage.MessageLevel.ERROR || level == ConsoleMessage.MessageLevel.WARNING) {
                note("$level: ${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})")
            }
            return true
        }

        // A dialog could be asking to spend currency, so every one is declined.
        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            result.cancel()
            return true
        }

        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            result.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult,
        ): Boolean {
            result.cancel()
            return true
        }
    }

    private companion object {
        const val PROBE_VERSION = 1
        const val EVALUATE_TIMEOUT_MILLIS = 10_000L
        const val MAX_LINES = 50
        const val MAX_LINE = 500
    }
}
