package com.chapterchain.app.webview

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.chapterchain.app.domain.FailureCategory
import com.chapterchain.app.domain.RunFailure
import com.chapterchain.app.domain.UserAgents

object WebViewFactory {
    /**
     * A new WebView bound to one account's profile. A profile can only be bound before first use, so
     * switching accounts always means a new WebView. Main thread only.
     */
    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun create(context: Context, profileName: String): WebView {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            throw RunFailure(
                FailureCategory.PROFILE_UNSUPPORTED,
                "Update Android System WebView (or Chrome) from the Play Store, then try again.",
            )
        }
        ProfileStore.getInstance().getOrCreateProfile(profileName)
        val webView = WebView(context)
        WebViewCompat.setProfile(webView, profileName)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = UserAgents.mobileChrome(userAgentString)
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        // Sign-in spans www, identity and api2 subdomains.
        val cookies = WebViewCompat.getProfile(webView).cookieManager
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(webView, true)
        return webView
    }
}
