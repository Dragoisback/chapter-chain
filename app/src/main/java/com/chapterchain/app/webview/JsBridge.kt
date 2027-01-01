package com.chapterchain.app.webview

import android.webkit.JavascriptInterface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import java.util.concurrent.ConcurrentHashMap

/**
 * The only thing page scripts can call. It accepts a report for a one-time token the app just
 * issued and does nothing else, so other frames cannot use it to claim a chapter is unlocked.
 */
class WaiterBridge {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()

    fun expect(token: String): Deferred<String> = CompletableDeferred<String>().also { pending[token] = it }

    fun forget(token: String) {
        pending.remove(token)
    }

    /** Called on a WebView binder thread. */
    @JavascriptInterface
    fun report(token: String?, json: String?) {
        if (token == null || json == null || json.length > MAX_REPORT_CHARS) return
        pending.remove(token)?.complete(json)
    }

    companion object {
        const val NAME = "CCBridge"
        private const val MAX_REPORT_CHARS = 200_000
    }
}
