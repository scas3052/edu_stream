package org.edustream.app.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import kotlinx.coroutines.delay

/** Compose-observable mirror of the player. */
@Stable
class PlayerUiState(val player: Player) {
    var isPlaying by mutableStateOf(false)
    var playWhenReady by mutableStateOf(false)
    var playbackState by mutableIntStateOf(Player.STATE_IDLE)
    var positionMs by mutableLongStateOf(0L)
    var bufferedMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var aspectRatio by mutableFloatStateOf(16f / 9f)
    var videoHeight by mutableIntStateOf(0)
    var error by mutableStateOf<PlaybackException?>(null)
    var speed by mutableFloatStateOf(1f)
    var tracks by mutableStateOf(Tracks.EMPTY)
    var cues by mutableStateOf<List<Cue>>(emptyList())
    var mediaId by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var subtitle by mutableStateOf("")
    var hasNext by mutableStateOf(false)
    var hasPrevious by mutableStateOf(false)
    /** Paused at the end of a lesson that has a next one (pauseAtEndOfMediaItems) -> "Up next" countdown. */
    var pausedAtEnd by mutableStateOf(false)
    var textEnabled by mutableStateOf(false)

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sync()
        override fun onCues(cueGroup: CueGroup) {
            cues = cueGroup.cues
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) pausedAtEnd = false
            else if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) pausedAtEnd = true
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            pausedAtEnd = false
        }
    }

    fun start() {
        player.addListener(listener)
        sync()
        cues = player.currentCues.cues
    }

    fun stop() = player.removeListener(listener)

    fun sync() {
        isPlaying = player.isPlaying
        playWhenReady = player.playWhenReady
        playbackState = player.playbackState
        error = player.playerError
        speed = player.playbackParameters.speed
        tracks = player.currentTracks
        val vs = player.videoSize
        if (vs.width > 0 && vs.height > 0) {
            aspectRatio = vs.width * vs.pixelWidthHeightRatio / vs.height
            videoHeight = vs.height
        }
        mediaId = player.currentMediaItem?.mediaId
        title = player.mediaMetadata.title?.toString() ?: player.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
        subtitle = player.mediaMetadata.artist?.toString().orEmpty()
        hasNext = player.hasNextMediaItem()
        hasPrevious = player.hasPreviousMediaItem()
        textEnabled = !player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        poll()
    }

    fun poll() {
        positionMs = player.currentPosition.coerceAtLeast(0)
        bufferedMs = player.bufferedPosition.coerceAtLeast(0)
        val d = player.duration
        durationMs = if (d == C.TIME_UNSET || d < 0) 0L else d
    }
}

@Composable
fun rememberPlayerUiState(player: Player): PlayerUiState {
    val state = remember(player) { PlayerUiState(player) }
    DisposableEffect(state) {
        state.start()
        onDispose { state.stop() }
    }
    LaunchedEffect(state, state.isPlaying) {
        while (true) {
            state.poll()
            delay(if (state.isPlaying) 200L else 1_000L)
        }
    }
    return state
}
