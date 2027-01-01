package com.chapterchain.app.webview

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.util.Log
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.chapterchain.app.domain.RunFailure

/**
 * Gives the background WebView a real window on a private virtual display, so the site is laid out
 * at phone size and its scripts run as if it were on screen. No overlay permission is involved.
 */
class HiddenWebViewHost(private val context: Context) {

    class Hosted(val webView: WebView, private val onRelease: () -> Unit) {
        fun release() = onRelease()
    }

    @Volatile
    private var virtualDisplayFailed = false

    /** Main thread only. Falls back to a laid-out but unattached WebView if no display can be made. */
    fun open(profileName: String): Hosted {
        if (virtualDisplayFailed) return unattached(profileName)
        return try {
            onVirtualDisplay(profileName)
        } catch (e: RunFailure) {
            throw e
        } catch (e: Exception) {
            virtualDisplayFailed = true
            Log.w(TAG, "VirtualDisplay Presentation unavailable; using unattached WebView fallback", e)
            unattached(profileName)
        }
    }

    private fun onVirtualDisplay(profileName: String): Hosted {
        val reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2)
        var display: VirtualDisplay? = null
        var presentation: Presentation? = null
        var webView: WebView? = null
        try {
            // Frames are never looked at, but must be consumed or rendering stalls.
            reader.setOnImageAvailableListener(
                { it.acquireLatestImage()?.close() },
                Handler(Looper.getMainLooper()),
            )
            val manager = context.getSystemService(DisplayManager::class.java)
            val virtual = checkNotNull(
                manager.createVirtualDisplay(
                    "chapterchain-hidden",
                    WIDTH,
                    HEIGHT,
                    DENSITY_DPI,
                    reader.surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
                ),
            )
            display = virtual
            val displayContext = context.createDisplayContext(virtual.display)
            val window = Presentation(displayContext, virtual.display)
            presentation = window
            val view = WebViewFactory.create(window.context, profileName)
            webView = view
            window.window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            window.setContentView(
                view,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            window.show()
            wake(view)
            return Hosted(view) {
                destroy(view)
                runCatching { window.dismiss() }
                virtual.release()
                reader.close()
            }
        } catch (e: Exception) {
            webView?.destroy()
            runCatching { presentation?.dismiss() }
            display?.release()
            reader.close()
            throw e
        }
    }

    @SuppressLint("RequiresFeature")
    private fun unattached(profileName: String): Hosted {
        val view = WebViewFactory.create(context, profileName)
        val density = context.resources.displayMetrics.density
        val width = (PHONE_WIDTH_DP * density).toInt()
        val height = (PHONE_HEIGHT_DP * density).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
        // With no window the page reports itself hidden, which makes the site hold back requests.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, REPORT_VISIBLE, ORIGINS)
        }
        wake(view)
        return Hosted(view) { destroy(view) }
    }

    private fun wake(view: WebView) {
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        view.onResume()
        view.resumeTimers()
    }

    @SuppressLint("RequiresFeature")
    private fun destroy(view: WebView) {
        runCatching { WebViewCompat.getProfile(view).cookieManager.flush() }
        runCatching {
            view.stopLoading()
            view.removeJavascriptInterface(WaiterBridge.NAME)
        }
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    private companion object {
        const val TAG = "HiddenWebViewHost"
        const val WIDTH = 1080
        const val HEIGHT = 1920

        /** 420 dpi makes a 1080 px display about 411 dp wide: an ordinary phone. */
        const val DENSITY_DPI = 420
        const val PHONE_WIDTH_DP = 411
        const val PHONE_HEIGHT_DP = 731

        const val REPORT_VISIBLE =
            "Object.defineProperty(Document.prototype,'visibilityState',{configurable:true,get:()=>'visible'});" +
                "Object.defineProperty(Document.prototype,'hidden',{configurable:true,get:()=>false});"

        val ORIGINS = setOf("https://wuxiaworld.com", "https://*.wuxiaworld.com")
    }
}
