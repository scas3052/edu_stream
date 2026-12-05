package org.edustream.app.playback

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class YtPlayback(
    val videoId: String? = null,
    val title: String = "",
    val channel: String = "",
    val thumbnail: String = "",
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val ready: Boolean = false,
)

/**
 * PARTNER DEMO. Keeps YouTube's embedded player page alive outside the watch screen so it can keep playing while the
 * app is in the background, and mirrors its state to [YouTubeBackgroundService] (media notification, lock screen).
 * Only used when Settings > Partner demo is on; otherwise the embed lives and dies with the watch screen.
 */
class YouTubeWebSession(private val app: Context) {
    private val _state = MutableStateFlow(YtPlayback())
    val state: StateFlow<YtPlayback> = _state.asStateFlow()
    private var web: WebView? = null
    private var host: MutableContextWrapper? = null
    private var controller: ListenableFuture<MediaController>? = null

    /** The one WebView of the session; created on first use and handed to whichever screen shows the player. */
    @SuppressLint("SetJavaScriptEnabled")
    fun acquire(activity: Context): WebView {
        web?.let {
            host?.setBaseContext(activity)
            (it.parent as? ViewGroup)?.removeView(it)
            return it
        }
        val wrapper = MutableContextWrapper(activity)
        val w = WebView(wrapper).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            // keep the page's process at full priority while no window shows it
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            addJavascriptInterface(JsBridge { playing, pos, dur ->
                _state.update { it.copy(playing = playing, positionMs = pos, durationMs = dur, ready = true) }
            }, "EduBridge")
        }
        host = wrapper
        web = w
        return w
    }

    /** The watch screen goes away: the page stays alive, it just no longer has a window. */
    fun release(view: WebView) {
        if (view !== web) return
        (view.parent as? ViewGroup)?.removeView(view)
        host?.setBaseContext(app)
    }

    /** Runs on every page load: reports the player state to the app and stops the page from noticing it is hidden. */
    fun inject(view: WebView) {
        view.evaluateJavascript(INJECTED_SCRIPT, null)
    }

    fun setVideo(id: String) {
        if (_state.value.videoId == id) return
        _state.value = YtPlayback(videoId = id)
    }

    fun setMetadata(title: String, channel: String, thumbnail: String) {
        _state.update { it.copy(title = title, channel = channel, thumbnail = thumbnail) }
    }

    fun play() {
        _state.update { it.copy(playing = true) }
        video("v.play()")
    }

    fun pause() {
        _state.update { it.copy(playing = false) }
        video("v.pause()")
    }

    fun seekTo(ms: Long) {
        _state.update { it.copy(positionMs = ms) }
        video("v.currentTime=${ms / 1000.0}")
    }

    /** Starts the media-notification service (the controller binds to it). */
    fun connect() {
        if (controller != null) return
        val token = SessionToken(app, ComponentName(app, YouTubeBackgroundService::class.java))
        controller = MediaController.Builder(app, token).buildAsync()
    }

    /** Partner demo switched off: stop everything. */
    fun shutdown() {
        video("v.pause()")
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        web?.takeIf { it.parent == null }?.destroy()
        if (web?.parent == null) {
            web = null
            host = null
        }
        _state.value = YtPlayback()
    }

    private fun video(code: String) {
        web?.evaluateJavascript("(function(){var v=document.querySelector('video');if(!v)return;$code})()", null)
    }

    private companion object {
        val INJECTED_SCRIPT = """
            (function(){
              if (window.__eduInjected) return; window.__eduInjected = true;
              try {
                Object.defineProperty(document,'hidden',{get:function(){return false}});
                Object.defineProperty(document,'visibilityState',{get:function(){return 'visible'}});
              } catch(e) {}
              document.addEventListener('visibilitychange',function(e){e.stopImmediatePropagation()},true);
              function report(){
                var v=document.querySelector('video'); if(!v) return;
                EduBridge.state(!v.paused&&!v.ended, Math.floor(v.currentTime*1000), isFinite(v.duration)?Math.floor(v.duration*1000):0);
              }
              ['play','pause','playing','ended','seeked'].forEach(function(t){document.addEventListener(t,report,true)});
              setInterval(report,1000);
            })();
        """.trimIndent()
    }
}

/** Called from the page; runs on a WebView thread. */
class JsBridge(private val onState: (playing: Boolean, positionMs: Long, durationMs: Long) -> Unit) {
    @JavascriptInterface
    fun state(playing: Boolean, positionMs: Long, durationMs: Long) = onState(playing, positionMs, durationMs)
}
