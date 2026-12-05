package org.edustream.app.ui.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import okhttp3.OkHttpClient
import org.edustream.app.playback.PlayerFactory

/**
 * Frame previews while scrubbing: a second, muted, lowest-quality player that seeks to key frames under the finger.
 * Created on the first drag and released a little while after the last one, so it costs nothing otherwise.
 */
class SeekPreviewEngine(private val context: Context, private val client: OkHttpClient) {
    private var player: ExoPlayer? = null
    private var itemId: String? = null
    private var lastSeekMs = -1L
    private val handler = Handler(Looper.getMainLooper())
    private val releaser = Runnable { release() }

    val isReady: Boolean get() = player?.let { it.playbackState == ExoPlayer.STATE_READY || it.playbackState == ExoPlayer.STATE_BUFFERING } == true

    fun begin(item: MediaItem, view: TextureView) {
        handler.removeCallbacks(releaser)
        val p = player ?: PlayerFactory.createPreviewPlayer(context, client).also { player = it }
        if (itemId != item.mediaId) {
            p.setMediaItem(item.buildUpon().setSubtitleConfigurations(emptyList()).build())
            p.prepare()
            itemId = item.mediaId
        }
        p.setVideoTextureView(view)
    }

    fun seekTo(positionMs: Long) {
        val p = player ?: return
        if (Math.abs(positionMs - lastSeekMs) < 400) return
        lastSeekMs = positionMs
        p.seekTo(positionMs)
    }

    fun end(view: TextureView?) {
        view?.let { player?.clearVideoTextureView(it) }
        handler.removeCallbacks(releaser)
        handler.postDelayed(releaser, 20_000)
    }

    fun release() {
        handler.removeCallbacks(releaser)
        player?.release()
        player = null
        itemId = null
        lastSeekMs = -1
    }
}
