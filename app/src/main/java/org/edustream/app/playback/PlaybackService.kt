package org.edustream.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.edustream.adguard.playback.PlaybackAdWatchdog
import org.edustream.app.EduStreamApp
import org.edustream.app.ui.MainActivity
import java.util.concurrent.Executors

/**
 * Owns the player so that audio keeps going when the app is in the background or the screen is locked.
 * The media session provides the notification, lock-screen controls and headset / Bluetooth media buttons.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private var watchdog: PlaybackAdWatchdog? = null
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val graph get() = (application as EduStreamApp).graph
    private val watchedThisSession = LinkedHashSet<String>()

    private val saveTicker = object : Runnable {
        override fun run() {
            saveResume()
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        player = PlayerFactory.createMainPlayer(this, graph.http.player)
        watchdog = graph.adGuard.attachToPlayer(player) // AdGuard: playback safety net (layer 4)
        player.addListener(queueListener)

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Notification / lock-screen artwork is loaded through the app's own HTTP stack (and so the ad blocker).
        val artwork = DataSourceBitmapLoader(
            MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor()),
            OkHttpDataSource.Factory(graph.http.images),
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setBitmapLoader(artwork)
            .setCallback(SessionCallback())
            .build()
        handler.post(saveTicker)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        saveResume()
        handler.removeCallbacksAndMessages(null)
        watchdog?.detach()
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map { graph.mediaItems.resolve(it) }.toMutableList())
    }

    // ------------------------------------------------------------------ queue, autoplay, resume

    private val queueListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val id = mediaItem?.mediaId ?: return
            watchedThisSession += id
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                val resume = graph.resumeStore.resumePositionFor(id)
                if (resume > 0) player.seekTo(resume)
            }
            trimHistory()
            ensureNextQueued()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            saveResume()
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) onLessonFinished()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) ensureNextQueued()
            if (playbackState == Player.STATE_ENDED) saveResume()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            val oldId = oldPosition.mediaItem?.mediaId ?: return
            if (oldId != newPosition.mediaItem?.mediaId && reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                graph.resumeStore.get(oldId)?.let { graph.resumeStore.save(oldId, it.durationMs, it.durationMs) }
            }
        }
    }

    private fun onLessonFinished() {
        saveResume()
        if (!graph.settings.autoplay.value || !player.hasNextMediaItem()) return
        // The watch screen shows its own countdown; in the background / picture-in-picture we continue by ourselves.
        handler.postDelayed({
            if (graph.uiPresence.countdownOnScreen || player.playWhenReady || !player.hasNextMediaItem()) return@postDelayed
            player.seekToNextMediaItem()
            player.play()
        }, 2_000)
    }

    private fun ensureNextQueued() {
        val current = player.currentMediaItem?.mediaId ?: return
        if (player.hasNextMediaItem()) return
        scope.launch {
            graph.repository.details(current) // makes the related list available
            val next = graph.repository.nextAfter(current, exclude = watchedThisSession) ?: return@launch
            if (player.currentMediaItem?.mediaId != current || player.hasNextMediaItem()) return@launch
            graph.mediaItems.create(next)?.let { player.addMediaItem(it) }
        }
    }

    private fun trimHistory() {
        val index = player.currentMediaItemIndex
        if (index > 2) player.removeMediaItems(0, index - 2)
    }

    private fun saveResume() {
        if (!::player.isInitialized) return
        val item = player.currentMediaItem ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        graph.resumeStore.save(item.mediaId, player.currentPosition, duration)
    }
}
