package com.chapterchain.app.ui.account

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import com.chapterchain.app.AppContainer
import com.chapterchain.app.ChapterChainApp
import com.chapterchain.app.domain.Account
import com.chapterchain.app.domain.ChapterUrls
import com.chapterchain.app.ui.ChapterChainTheme
import com.chapterchain.app.ui.openExternally
import com.chapterchain.app.ui.toast
import com.chapterchain.app.webview.WebViewFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val SITE_HOST = "www.wuxiaworld.com"

/** How long the page must keep saying "signed out" before a later sign-in counts as a new one. */
private const val SIGNED_OUT_STABLE_MILLIS = 3_000L

/**
 * A visible browser bound to one account's profile, for signing in by hand, completing a verification
 * check or looking around. Nothing here is automated: it only watches whether you are signed in.
 */
class BrowserActivity : ComponentActivity() {
    private var webView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as ChapterChainApp).container
        val accountId = intent.getLongExtra(EXTRA_ACCOUNT_ID, -1L)
        val startUrl = intent.getStringExtra(EXTRA_URL)?.takeIf { ChapterUrls.parse(it) != null }
            ?: "${ChapterUrls.SITE}/"

        when {
            !container.profiles.isSupported -> leave("Update Android System WebView first.")
            container.coordinator.isActive -> leave("Wait for the update to finish, or stop it first.")
            else -> setContent {
                ChapterChainTheme {
                    var account by remember { mutableStateOf<Account?>(null) }
                    LaunchedEffect(Unit) {
                        account = container.accounts.byId(accountId)
                        if (account == null) leave("This account no longer exists.")
                    }
                    account?.let { BrowserScreen(container, it, startUrl) }
                }
            }
        }
    }

    private fun leave(reason: String) {
        toast(reason)
        finish()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun BrowserScreen(container: AppContainer, account: Account, startUrl: String) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val live by container.coordinator.live.collectAsStateWithLifecycle()
        var progress by remember { mutableIntStateOf(0) }
        var canGoBack by remember { mutableStateOf(false) }
        var loginState by remember { mutableStateOf("unknown") }
        var recorded by remember { mutableStateOf(false) }

        fun record() {
            recorded = true
            scope.launch { container.accounts.markSignedIn(account.id, System.currentTimeMillis()) }
        }

        BackHandler(enabled = canGoBack) { webView?.goBack() }

        // A sign-in you complete here counts as the account's forced re-login, so that the next run
        // does not wipe it and run into the same check again.
        LaunchedEffect(account.id) {
            val probe = container.probeSource
            var signedOutSince = 0L
            var wasSignedOut = false
            while (true) {
                delay(1_000)
                val view = webView ?: continue
                if (view.url?.let { Uri.parse(it).host } != SITE_HOST) continue
                val state = readLoginState(view, probe)
                loginState = state
                val now = System.currentTimeMillis()
                when (state) {
                    "out" -> {
                        if (signedOutSince == 0L) signedOutSince = now
                        if (now - signedOutSince >= SIGNED_OUT_STABLE_MILLIS) wasSignedOut = true
                    }

                    "in" -> {
                        signedOutSince = 0L
                        if (wasSignedOut) {
                            wasSignedOut = false
                            record()
                        }
                    }

                    else -> signedOutSince = 0L
                }
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(account.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Close browser")
                        }
                    },
                    actions = {
                        IconButton(onClick = { webView?.loadUrl("${ChapterUrls.SITE}/") }) {
                            Icon(Icons.Filled.Home, contentDescription = "Home page")
                        }
                        IconButton(onClick = { webView?.reload() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Reload")
                        }
                    },
                )
            },
            bottomBar = {
                Surface(tonalElevation = 3.dp) {
                    Column(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when {
                                    recorded -> "Sign-in recorded."
                                    loginState == "in" -> "Signed in."
                                    loginState == "out" -> "Signed out. Sign in on the page."
                                    else -> "Checking sign-in…"
                                },
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(onClick = ::record, enabled = loginState == "in" && !recorded) {
                                Text("I just signed in")
                            }
                        }
                        Text(
                            "Opening a locked chapter here spends currency, as in any signed-in browser.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                if (live != null) {
                    Text(
                        "An update is running. Changes here may interfere with it.",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                if (progress in 1..99) {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                }
                AndroidView(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    factory = { viewContext ->
                        WebViewFactory.create(viewContext, account.profileName).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                    progress = newProgress
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    if (!request.isForMainFrame || isSiteAddress(request.url)) return false
                                    // Anything off the site opens outside this signed-in profile.
                                    if (request.url.scheme == "https") context.openExternally(request.url.toString())
                                    return true
                                }

                                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                    canGoBack = view.canGoBack()
                                }
                            }
                            webView = this
                            loadUrl(startUrl)
                        }
                    },
                )
            }
        }
    }

    private fun isSiteAddress(uri: Uri): Boolean {
        val host = uri.host.orEmpty().lowercase()
        return uri.scheme == "https" && (host == "wuxiaworld.com" || host.endsWith(".wuxiaworld.com"))
    }

    /** "in", "out" or "unknown", read with the same probe the background runs use. */
    private suspend fun readLoginState(view: WebView, probe: String): String {
        if (evaluate(view, "!!window.__cc") != "true") evaluate(view, probe)
        val raw = evaluate(view, "(function(){try{return window.__cc.loginState().state}catch(e){return 'unknown'}})()")
        return raw?.trim('"') ?: "unknown"
    }

    private suspend fun evaluate(view: WebView, script: String): String? = withTimeoutOrNull(5_000) {
        suspendCancellableCoroutine { continuation ->
            view.evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it) }
        }
    }

    override fun onPause() {
        // Write cookies out now, so the hidden browser sees this sign-in even if the app is closed.
        webView?.let { WebViewCompat.getProfile(it).cookieManager.flush() }
        super.onPause()
    }

    override fun onDestroy() {
        webView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ACCOUNT_ID = "accountId"
        private const val EXTRA_URL = "url"

        fun intent(context: Context, accountId: Long, url: String? = null): Intent =
            Intent(context, BrowserActivity::class.java)
                .putExtra(EXTRA_ACCOUNT_ID, accountId)
                .putExtra(EXTRA_URL, url)
    }
}
