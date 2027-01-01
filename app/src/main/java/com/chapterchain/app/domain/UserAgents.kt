package com.chapterchain.app.domain

object UserAgents {
    private val WEBVIEW_TOKEN = Regex(";\\s*wv\\b")
    private val VERSION_TOKEN = Regex("\\s*\\bVersion/\\d+(?:\\.\\d+)*")

    /** The system WebView's own user agent without the two markers that set it apart from Chrome. */
    fun mobileChrome(systemDefault: String): String =
        systemDefault.replace(WEBVIEW_TOKEN, "").replace(VERSION_TOKEN, "")
}
