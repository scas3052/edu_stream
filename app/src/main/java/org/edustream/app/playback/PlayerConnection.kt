package org.edustream.app.playback

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** UI-side handle to the player that lives in [PlaybackService]. */
class PlayerConnection(private val context: Context) {
    private var future: ListenableFuture<MediaController>? = null
    private val _player = MutableStateFlow<Player?>(null)
    val player: StateFlow<Player?> = _player.asStateFlow()
    private var videoEnabled = true

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token).buildAsync()
        future = f
        f.addListener({
            _player.value = try {
                f.get()
            } catch (_: Exception) {
                null
            }
            applyVideoEnabled()
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        future?.let { MediaController.releaseFuture(it) }
        future = null
        _player.value = null
    }

    /** Video decoding is switched off while no video surface is visible (background play saves battery and data). */
    fun setVideoEnabled(enabled: Boolean) {
        if (videoEnabled == enabled) return
        videoEnabled = enabled
        applyVideoEnabled()
    }

    private fun applyVideoEnabled() {
        val p = _player.value ?: return
        val params = p.trackSelectionParameters
        if (params.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO) == !videoEnabled) return
        p.trackSelectionParameters = params.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !videoEnabled).build()
    }
}

/** Shared between the UI and the service: is the watch screen showing its own "Up next" countdown? */
class PlaybackUiPresence {
    @Volatile var countdownOnScreen: Boolean = false
}
