package org.edustream.adguard.playback

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.emsg.EventMessage
import androidx.media3.extractor.metadata.scte35.SpliceInsertCommand
import org.edustream.adguard.AdGuard
import org.edustream.adguard.stats.Layer
import org.edustream.adguard.stream.Scte35

/**
 * Layer 4 - the safety net while a lesson plays (also in the background).
 *
 *  - Ads baked into the video file: if the API declared ad breaks and the stream is exactly that much longer than
 *    the lesson, the breaks are skipped when playback reaches them. If the lengths do not add up, nothing is skipped.
 *  - In-stream SCTE-35 signals (splice_insert in TS, emsg events) that survived the playlist cleaning: skipped by
 *    seeking past the announced break (on-demand streams only).
 *  - Items in the queue that are not one of the student's lessons are skipped.
 *  - Fail-safe: if playback fails after the ad blocker changed something for this lesson, the lesson is reloaded
 *    once with stream cleaning switched off for it - it plays rather than shows an error.
 *
 * Expected lesson length comes from MediaItem.mediaMetadata.extras[[EXTRA_EXPECTED_DURATION_MS]].
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackAdWatchdog internal constructor(
    private val guard: AdGuard,
    private val player: ExoPlayer,
) : Player.Listener {

    private data class SkipRange(val startMs: Long, val endMs: Long, val why: String)

    private val handler = Handler(player.applicationLooper)
    private var currentId: String? = null
    private val ranges = ArrayList<SkipRange>()
    private var declaredEvaluated = false
    private var failSafeUsed = false
    private var lastPositionMs = 0L

    private val tick = object : Runnable {
        override fun run() {
            check()
            if (player.isPlaying) handler.postDelayed(this, TICK_MS)
        }
    }

    internal fun attach() {
        player.addListener(this)
        registerQueue()
        resetFor(player.currentMediaItem)
    }

    fun detach() {
        player.removeListener(this)
        handler.removeCallbacksAndMessages(null)
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        registerQueue()
        evaluateDeclaredBreaks()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        resetFor(mediaItem)
        verifyTrusted(mediaItem)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY) evaluateDeclaredBreaks()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        handler.removeCallbacks(tick)
        if (isPlaying) handler.post(tick)
    }

    override fun onMetadata(metadata: Metadata) {
        if (!guard.isEnabled) return
        for (i in 0 until metadata.length()) {
            when (val entry = metadata.get(i)) {
                is SpliceInsertCommand -> if (entry.outOfNetworkIndicator && !entry.spliceEventCancelIndicator &&
                    entry.breakDurationUs != C.TIME_UNSET && entry.breakDurationUs > 0
                ) {
                    val announced = entry.programSplicePlaybackPositionUs
                    val start = if (announced != C.TIME_UNSET && announced / 1000 in 0..player.duration.coerceAtLeast(0)) announced / 1000 else player.currentPosition
                    addRange(start, start + entry.breakDurationUs / 1000, "in-stream SCTE-35 ad break")
                }
                is EventMessage -> if (entry.schemeIdUri.contains("scte35", ignoreCase = true)) {
                    val info = Scte35.decode(entry.messageData)
                    if (info?.isAdStart == true) {
                        val durMs = info.durationSec?.let { (it * 1000).toLong() } ?: entry.durationMs
                        if (durMs != C.TIME_UNSET && durMs > 0) {
                            val start = player.currentPosition
                            addRange(start, start + durMs, "in-stream SCTE-35 event")
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        val id = currentId ?: return
        if (!guard.isEnabled || failSafeUsed || !guard.hasActedOn(id)) return
        failSafeUsed = true
        guard.onFailSafe(id, error.errorCodeName + (error.message?.let { ": $it" } ?: ""))
        val position = lastPositionMs
        handler.post {
            player.prepare()
            if (position > 0) player.seekTo(position)
        }
    }

    // ------------------------------------------------------------------

    private fun registerQueue() {
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            val uri = item.localConfiguration?.uri?.toString() ?: continue
            guard.trust.beginPlayback(item.mediaId, uri, expectedMs(item))
        }
    }

    private fun resetFor(item: MediaItem?) {
        currentId = item?.mediaId
        ranges.clear()
        declaredEvaluated = false
        failSafeUsed = false
        lastPositionMs = 0
        if (guard.trust.bypassVideoId != null && guard.trust.bypassVideoId != item?.mediaId) guard.trust.bypassVideoId = null
    }

    private fun verifyTrusted(item: MediaItem?) {
        val id = item?.mediaId ?: return
        if (!guard.isEnabled || id.isEmpty() || !guard.trust.hasCatalog() || guard.trust.isKnownContentId(id)) return
        guard.note(Layer.PLAYBACK, "Skipped an item that is not one of your lessons", id)
        handler.post {
            if (player.currentMediaItem?.mediaId != id) return@post
            if (player.hasNextMediaItem()) player.seekToNextMediaItem() else player.pause()
        }
    }

    private fun evaluateDeclaredBreaks() {
        val id = currentId ?: return
        if (declaredEvaluated || !guard.isEnabled) return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0 || !player.isCurrentMediaItemSeekable) return
        declaredEvaluated = true
        val expected = player.currentMediaItem?.let { expectedMs(it) } ?: 0L
        if (expected <= 0) return
        val breaks = guard.declaredBreaksFor(id).sortedBy { it.startSec }
        val tolerance = maxOf(2_500L, expected * 3 / 100)
        if (breaks.isEmpty()) {
            if (duration > expected + maxOf(5_000L, expected / 10)) {
                guard.note(
                    Layer.PLAYBACK, "Stream is %.0fs longer than the lesson".format((duration - expected) / 1000.0), id,
                    listOf("Possible ads without markers - left in place because the ad blocker is not confident where they are"),
                )
            }
            return
        }
        val total = breaks.sumOf { (it.durationSec * 1000).toLong() }
        if (Math.abs(duration - (expected + total)) <= tolerance) {
            var offset = 0L
            for (b in breaks) {
                val start = (b.startSec * 1000).toLong() + offset
                val len = (b.durationSec * 1000).toLong()
                addRange(start, start + len, "ad baked into the video (the API declared it at %.0fs; stream length confirms it)".format(b.startSec))
                offset += len
            }
        } else if (Math.abs(duration - expected) <= tolerance) {
            guard.note(Layer.PLAYBACK, "API declared ad breaks, but the stream has none baked in", id, listOf("nothing to skip"))
        }
    }

    private fun addRange(startMs: Long, endMs: Long, why: String) {
        if (endMs <= startMs || ranges.any { Math.abs(it.startMs - startMs) < 1_000 }) return
        if (!player.isCurrentMediaItemSeekable || player.isCurrentMediaItemLive) {
            guard.note(Layer.PLAYBACK, "Ad break detected in a live stream", currentId.orEmpty(), listOf("live streams cannot be skipped ahead"))
            return
        }
        ranges += SkipRange(startMs, endMs, why)
        check()
    }

    private fun check() {
        if (!guard.isEnabled) return
        val pos = player.currentPosition
        lastPositionMs = pos
        val hit = ranges.firstOrNull { pos >= it.startMs - 150 && pos < it.endMs - 250 } ?: return
        val target = minOf(hit.endMs, if (player.duration > 0) player.duration else hit.endMs)
        player.seekTo(target)
        guard.recordSkip(currentId.orEmpty(), pos, target, hit.why)
    }

    private fun expectedMs(item: MediaItem): Long = item.mediaMetadata.extras?.getLong(EXTRA_EXPECTED_DURATION_MS, 0L) ?: 0L

    companion object {
        /** Put the lesson length the API reported (ms) into MediaMetadata extras under this key. */
        const val EXTRA_EXPECTED_DURATION_MS = "org.edustream.adguard.EXPECTED_DURATION_MS"
        private const val TICK_MS = 250L
    }
}
