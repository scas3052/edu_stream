package org.edustream.app.ui.youtube

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView

/** Holds the full-screen view the embedded player asks us to show (its fullscreen button). */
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

/** Put this last inside the screen's root Box so it can cover the whole screen and handle Back first. */
@Composable
fun FullscreenOverlay(state: FullscreenState) {
    BackHandler(enabled = state.view != null) { state.exit() }
    state.view?.let { v -> AndroidView(factory = { v }, modifier = Modifier.fillMaxSize().background(Color.Black)) }
}

private val ALLOWED_HOSTS = listOf("youtube.com", "youtube-nocookie.com", "google.com", "gstatic.com", "googlevideo.com", "ytimg.com")

private fun isAllowedHost(host: String?) = host != null && ALLOWED_HOSTS.any { host == it || host.endsWith(".$it") }

/**
 * YouTube's official embedded player in a WebView. YouTube requires embedded players to identify the app, so the
 * embed page is requested with a Referer of https://<this app's id>. YouTube's own ads play as normal; the app's ad
 * blocker is not involved because this WebView does not use the app's network stack.
 *
 * [onError] is called with a short reason when the player page itself can't be loaded.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeEmbed(videoId: String, fullscreen: FullscreenState, modifier: Modifier = Modifier, onError: (String) -> Unit = {}) {
    val context = LocalContext.current
    val origin = "https://${context.packageName}"
    val reportError by rememberUpdatedState(onError)
    AndroidView(
        modifier = modifier.background(Color.Black),
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(AndroidColor.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = object : WebViewClient() {
                    // Stay on YouTube: any other link opened from the player is ignored.
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.isForMainFrame && !isAllowedHost(request.url.host)

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) reportError(error.description?.toString() ?: "The player page didn't load")
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                        if (request.isForMainFrame) reportError("YouTube answered HTTP ${errorResponse.statusCode}")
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
                }
            }
        },
        update = { web ->
            if (web.tag != videoId) {
                web.tag = videoId
                val url = "https://www.youtube.com/embed/$videoId?autoplay=1&playsinline=1&rel=0&origin=$origin&widget_referrer=$origin"
                web.loadUrl(url, mapOf("Referer" to origin))
            }
        },
        onRelease = { it.destroy() },
    )
}
