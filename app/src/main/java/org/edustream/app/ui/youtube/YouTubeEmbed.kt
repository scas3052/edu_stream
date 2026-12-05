package org.edustream.app.ui.youtube

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Color as AndroidColor
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.edustream.app.ui.LocalGraph

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Full-screen mode for the embedded player. The player's view goes straight into the window (not through Compose),
 * so the video keeps playing, the screen turns to landscape and the system bars hide; leaving restores all of it.
 */
class FullscreenState(private val activity: Activity?) {
    var active by mutableStateOf(false)
        private set
    private var view: View? = null
    private var callback: WebChromeClient.CustomViewCallback? = null
    private var previousOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    fun show(customView: View, cb: WebChromeClient.CustomViewCallback) {
        val a = activity
        if (a == null || view != null) {
            cb.onCustomViewHidden()
            return
        }
        view = customView
        callback = cb
        previousOrientation = a.requestedOrientation
        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        customView.setBackgroundColor(AndroidColor.BLACK)
        (a.window.decorView as ViewGroup).addView(
            customView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        WindowCompat.getInsetsController(a.window, a.window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        active = true
    }

    /** The page left full screen by itself (the player's own button). */
    fun hide() = leave(notifyPage = false)

    /** Back was pressed or the screen is closing. */
    fun exit() = leave(notifyPage = true)

    private fun leave(notifyPage: Boolean) {
        val v = view ?: return
        val a = activity
        (v.parent as? ViewGroup)?.removeView(v)
        view = null
        if (notifyPage) callback?.onCustomViewHidden()
        callback = null
        if (a != null) {
            a.requestedOrientation = previousOrientation
            WindowCompat.getInsetsController(a.window, a.window.decorView).show(WindowInsetsCompat.Type.systemBars())
        }
        active = false
    }
}

@Composable
fun rememberFullscreenState(): FullscreenState {
    val context = LocalContext.current
    val state = remember { FullscreenState(context.findActivity()) }
    DisposableEffect(state) { onDispose { state.exit() } }
    return state
}

/** Back leaves full screen first. */
@Composable
fun FullscreenBackHandler(state: FullscreenState) {
    BackHandler(enabled = state.active) { state.exit() }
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
    val graph = LocalGraph.current
    // Partner demo: the page lives in the app-wide session so it survives this screen (and keeps playing in the background).
    val session = if (graph.settings.partnerBackgroundDemo.value) graph.ytSession else null
    var webView by remember { mutableStateOf<WebView?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    // YouTube's terms don't allow playback while the player isn't visible: stop when the app is hidden
    // (picture-in-picture keeps the player visible, so it keeps playing there).
    DisposableEffect(lifecycleOwner, webView) {
        val web = webView
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            if (session != null) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> if (web != null && activity?.isInPictureInPictureMode != true) {
                    web.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){v.pause()})", null)
                    web.onPause()
                }
                Lifecycle.Event.ON_START -> web?.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    AndroidView(
        modifier = modifier.background(Color.Black),
        factory = { ctx ->
            (if (session != null) session.acquire(ctx) else WebView(ctx)).apply {
                webView = this
                setBackgroundColor(AndroidColor.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        session?.inject(view)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        session?.inject(view)
                    }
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
                        fullscreen.show(view, callback)
                    }

                    override fun onHideCustomView() {
                        fullscreen.hide()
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
        onRelease = {
            webView = null
            if (session != null) session.release(it) else it.destroy()
        },
    )
}
