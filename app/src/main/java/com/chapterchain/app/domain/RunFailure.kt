package com.chapterchain.app.domain

/** Every way a run can stop on error. */
enum class FailureCategory(val title: String) {
    HYDRATION_TIMEOUT("Chapter did not unlock or load"),
    NAVIGATION_NOT_DETECTED("Next-chapter controls not found"),
    LOGIN_FAILED("Sign-in failed"),
    INVALID_CREDENTIALS("Email or password rejected"),
    CAPTCHA("CAPTCHA needs you"),
    CLOUDFLARE("Cloudflare check needs you"),
    TWO_FACTOR("Two-factor code needed"),
    MISSING_CREDENTIALS("No saved email and password"),
    PROFILE_UNSUPPORTED("Android System WebView needs an update"),
    NETWORK("Network error"),
    HTTP("Server error"),
    WEBVIEW_CRASHED("WebView crashed"),
    UNEXPECTED("Unexpected error"),
}

data class FailureDiagnostics(
    val currentUrl: String? = null,
    val targetUrl: String? = null,
    val pageTitle: String? = null,
    /** HTTP status, WebView error code and similar. */
    val webViewDetails: String? = null,
    /** JSON snapshot from the hydration waiter. */
    val hydrationJson: String? = null,
    val consoleMessages: List<String> = emptyList(),
)

class RunFailure(
    val category: FailureCategory,
    message: String,
    val diagnostics: FailureDiagnostics = FailureDiagnostics(),
    cause: Throwable? = null,
) : Exception(message, cause)
