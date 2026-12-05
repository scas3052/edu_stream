package org.edustream.app.ui.youtube

import android.annotation.SuppressLint
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

private fun embedHtml(videoId: String) = """
    <html><body style="margin:0;background:#000">
    <iframe src="https://www.youtube.com/embed/$videoId?playsinline=1&rel=0&autoplay=1"
        style="position:absolute;top:0;left:0;width:100%;height:100%;border:0"
        allow="autoplay; encrypted-media; picture-in-picture; fullscreen" allowfullscreen
        referrerpolicy="strict-origin-when-cross-origin"></iframe>
    </body></html>
""".trimIndent()

/**
 * YouTube's official embedded player (iframe in a WebView). YouTube's own ads play as normal; the app's ad blocker
 * is not involved because this WebView does not use the app's network stack.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeEmbed(videoId: String, fullscreen: FullscreenState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    AndroidView(
        modifier = modifier.background(Color.Black),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = object : WebViewClient() {
                    // Stay inside the embed: links in the player never navigate the page away.
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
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
                // The package-name origin satisfies the embedded player's referrer requirement.
                web.loadDataWithBaseURL("https://${context.packageName}", embedHtml(videoId), "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
}
