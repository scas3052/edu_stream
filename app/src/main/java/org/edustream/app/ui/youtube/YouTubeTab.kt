package org.edustream.app.ui.youtube

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView

/** Holds the full-screen view the page asks us to show (the player's fullscreen button). */
class FullscreenState {
    var view by mutableStateOf<View?>(null)
    var callback: WebChromeClient.CustomViewCallback? = null

    fun exit() {
        callback?.onCustomViewHidden()
        callback = null
        view = null
    }
}

@Composable
fun rememberFullscreenState(): FullscreenState = remember { FullscreenState() }

/** Put this after the tabs so it covers the whole screen and handles Back first. */
@Composable
fun FullscreenOverlay(state: FullscreenState) {
    BackHandler(enabled = state.view != null) { state.exit() }
    state.view?.let { v -> AndroidView(factory = { v }, modifier = Modifier.fillMaxSize().background(Color.Black)) }
}

/**
 * YouTube's own mobile site in a WebView: home, Explore, Shorts, search, comments, likes and sharing are all
 * YouTube's. YouTube's ads play as normal, and the app's ad blocker is not involved because a WebView does not use
 * the app's network stack. Signing in to Google can be refused inside embedded browsers; that is Google's policy.
 */
class YouTubeBrowser(private val context: Context, private val fullscreen: FullscreenState) {
    var canGoBack by mutableStateOf(false)
        private set

    val webView: WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val uri = request.url
                if (uri.scheme != "http" && uri.scheme != "https") return true // app-open links (vnd.youtube:, intent:)
                if (isYouTubeHost(uri.host)) return false
                openExternally(uri)
                return true
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                this@YouTubeBrowser.canGoBack = view.canGoBack()
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullscreen.view = view
                fullscreen.callback = callback
            }

            override fun onHideCustomView() {
                fullscreen.view = null
                fullscreen.callback = null
            }

            // Some devices crash when the page has no default poster.
            override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        loadUrl(HOME_URL)
    }

    fun goBack() {
        if (webView.canGoBack()) webView.goBack()
    }

    fun destroy() = webView.destroy()

    private fun openExternally(uri: Uri) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            // nothing on this device can open the link
        }
    }

    private companion object {
        const val HOME_URL = "https://m.youtube.com"
        val HOSTS = listOf("youtube.com", "youtu.be", "google.com", "gstatic.com", "googlevideo.com", "ytimg.com", "googleusercontent.com")

        fun isYouTubeHost(host: String?): Boolean = host != null && HOSTS.any { host == it || host.endsWith(".$it") }
    }
}

@Composable
fun YouTubeTab(browser: YouTubeBrowser) {
    BackHandler(enabled = browser.canGoBack) { browser.goBack() }
    // Leaving the tab pauses the page (and its video); coming back resumes it.
    DisposableEffect(browser) {
        browser.webView.onResume()
        onDispose { browser.webView.onPause() }
    }
    AndroidView(factory = { browser.webView }, modifier = Modifier.fillMaxSize().statusBarsPadding())
}
