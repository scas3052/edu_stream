package org.edustream.app.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.ClosedCaptionOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.edustream.app.data.Video
import org.edustream.app.ui.common.formatTime
import org.edustream.app.ui.theme.BrandRed
import kotlin.math.abs
import kotlin.math.roundToInt

private const val DOUBLE_TAP_MS = 280L
private const val SEEK_STEP_MS = 10_000L

private enum class DragMode { BRIGHTNESS, VOLUME, FULLSCREEN_SWIPE, SCRUB, NONE }
private data class LevelIndicator(val brightness: Boolean, val value: Float)

/**
 * The YouTube-style player: double-tap +/-10 s with ripple (taps stack), press-and-hold 2x, tap to show/hide
 * auto-hiding controls, seek bar with buffered range and frame preview, swipe up/down for fullscreen,
 * brightness (left) / volume (right) swipes in fullscreen, horizontal swipe to scrub, captions, settings,
 * "Up next" countdown, buffering / offline / error states with retry.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoPlayer(
    player: Player,
    ui: PlayerUiState,
    video: Video?,
    upNext: Video?,
    isFullscreen: Boolean,
    inPip: Boolean,
    online: Boolean,
    autoplay: Boolean,
    onAutoplayChange: (Boolean) -> Unit,
    onEnterFullscreen: () -> Unit,
    onExitFullscreen: () -> Unit,
    onCollapse: () -> Unit,
    onPlayNext: () -> Unit,
    onRetry: () -> Unit,
    onCaptionsChosen: (Boolean, String?) -> Unit,
    preview: SeekPreviewEngine,
    previewItem: MediaItem?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var scrubPosition by remember { mutableStateOf<Long?>(null) }
    var boosted by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<SeekFeedback?>(null) }
    var level by remember { mutableStateOf<LevelIndicator?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var upNextCancelled by remember(ui.mediaId) { mutableStateOf(false) }
    val taps = remember { TapState() }
    var previewView by remember { mutableStateOf<TextureView?>(null) }

    LaunchedEffect(controlsVisible, ui.isPlaying, interaction, scrubPosition, showSettings) {
        if (controlsVisible && ui.isPlaying && scrubPosition == null && !showSettings) {
            delay(3_000)
            controlsVisible = false
        }
    }
    LaunchedEffect(feedback?.time) {
        if (feedback != null) {
            delay(800)
            feedback = null
        }
    }
    LaunchedEffect(level) {
        if (level != null) {
            delay(900)
            level = null
        }
    }
    LaunchedEffect(online) {
        if (online && ui.error != null) onRetry()
    }

    fun showControls() {
        controlsVisible = true
        interaction++
    }

    fun seekBy(side: Int, at: Offset) {
        val now = SystemClock.uptimeMillis()
        taps.seekModeUntil = now + 800
        taps.seekSide = side
        val max = if (ui.durationMs > 0) ui.durationMs else Long.MAX_VALUE
        player.seekTo((player.currentPosition + side * SEEK_STEP_MS).coerceIn(0L, max))
        controlsVisible = false
        val prev = feedback
        feedback = if (prev != null && prev.side == side && now - prev.time < 900) prev.copy(seconds = prev.seconds + 10, tap = at, time = now)
        else SeekFeedback(side, 10, at, now)
    }

    fun onTap(at: Offset, width: Float) {
        val now = SystemClock.uptimeMillis()
        val side = if (at.x < width / 2) -1 else 1
        if (now < taps.seekModeUntil && side == taps.seekSide) {
            seekBy(side, at) // further taps keep stacking: 20 s, 30 s, ...
            return
        }
        if (now - taps.lastTap < DOUBLE_TAP_MS && side == taps.lastSide) {
            taps.pendingSingle?.cancel()
            taps.lastTap = 0
            seekBy(side, at)
            return
        }
        taps.lastTap = now
        taps.lastSide = side
        taps.pendingSingle?.cancel()
        taps.pendingSingle = scope.launch {
            delay(DOUBLE_TAP_MS)
            if (controlsVisible) controlsVisible = false else showControls()
        }
    }

    fun beginScrub(position: Long) {
        scrubPosition = position
        showControls()
        previewItem?.let { item -> previewView?.let { preview.begin(item, it) } }
        preview.seekTo(position)
    }

    fun endScrub(position: Long) {
        player.seekTo(position)
        scrubPosition = null
        preview.end(previewView)
        interaction++
    }

    BoxWithConstraints(modifier.background(Color.Black)) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val boxAspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 16f / 9f
        val aspect = ui.aspectRatio.takeIf { it > 0.1f } ?: (16f / 9f)
        val surfaceModifier = if (boxAspect > aspect) Modifier.fillMaxHeight().aspectRatio(aspect, matchHeightConstraintsFirst = true)
        else Modifier.fillMaxWidth().aspectRatio(aspect)

        // ---- video + captions
        key(player) {
            AndroidView(
                factory = { ctx -> SurfaceView(ctx).also { player.setVideoSurfaceView(it) } },
                onRelease = { player.clearVideoSurfaceView(it) },
                modifier = surfaceModifier.align(Alignment.Center),
            )
        }
        AndroidView(
            factory = { ctx -> SubtitleView(ctx).apply { setUserDefaultStyle(); setUserDefaultTextSize() } },
            update = {
                it.setCues(ui.cues)
                it.setBottomPaddingFraction(if (controlsVisible && !inPip) 0.2f else 0.08f)
            },
            modifier = surfaceModifier.align(Alignment.Center),
        )
        if (inPip) return@BoxWithConstraints

        // ---- gestures (the controls on top consume their own touches)
        Box(
            Modifier.fillMaxSize().pointerInput(isFullscreen, ui.durationMs, widthPx) {
                val slop = viewConfiguration.touchSlop
                val longPress = viewConfiguration.longPressTimeoutMillis
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val start = down.position
                    var outcome = 3 // 0 tap, 1 drag, 2 cancel, 3 long press
                    var dragDelta = Offset.Zero
                    val finished = withTimeoutOrNull(longPress) {
                        var o = 2
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id }
                            if (c == null || c.isConsumed) {
                                o = 2; break
                            }
                            if (c.changedToUp()) {
                                o = 0; break
                            }
                            if ((c.position - start).getDistance() > slop) {
                                dragDelta = c.position - start
                                o = 1; break
                            }
                        }
                        o
                    }
                    if (finished != null) outcome = finished
                    when (outcome) {
                        0 -> onTap(start, size.width.toFloat())
                        3 -> {
                            // press and hold: 2x while held
                            val previous = player.playbackParameters.speed
                            player.setPlaybackSpeed(2f)
                            boosted = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            do {
                                val ev = awaitPointerEvent()
                                ev.changes.forEach { it.consume() }
                            } while (ev.changes.any { it.pressed })
                            player.setPlaybackSpeed(previous)
                            boosted = false
                        }
                        1 -> {
                            val horizontal = abs(dragDelta.x) > abs(dragDelta.y)
                            val mode = when {
                                horizontal && ui.durationMs > 0 -> DragMode.SCRUB
                                horizontal -> DragMode.NONE
                                !isFullscreen -> DragMode.FULLSCREEN_SWIPE
                                start.x < size.width * 0.35f -> DragMode.BRIGHTNESS
                                start.x > size.width * 0.65f -> DragMode.VOLUME
                                else -> DragMode.FULLSCREEN_SWIPE
                            }
                            var total = dragDelta
                            var triggered = false
                            val startPos = player.currentPosition
                            val span = minOf(ui.durationMs, 180_000L).coerceAtLeast(1L)
                            var brightness = activity?.let { currentBrightness(it) } ?: 0.5f
                            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            var volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol
                            if (mode == DragMode.SCRUB) beginScrub(startPos)
                            drag(down.id) { change ->
                                val d = change.positionChange()
                                change.consume()
                                total += d
                                when (mode) {
                                    DragMode.SCRUB -> {
                                        val target = (startPos + (total.x / size.width) * span).toLong().coerceIn(0L, ui.durationMs)
                                        scrubPosition = target
                                        preview.seekTo(target)
                                    }
                                    DragMode.BRIGHTNESS -> if (activity != null) {
                                        brightness = (brightness - d.y / (size.height * 0.8f)).coerceIn(0.01f, 1f)
                                        setBrightness(activity, brightness)
                                        level = LevelIndicator(true, brightness)
                                    }
                                    DragMode.VOLUME -> {
                                        volume = (volume - d.y / (size.height * 0.8f)).coerceIn(0f, 1f)
                                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (volume * maxVol).roundToInt(), 0)
                                        level = LevelIndicator(false, volume)
                                    }
                                    DragMode.FULLSCREEN_SWIPE -> if (!triggered) {
                                        val threshold = 60.dp.toPx()
                                        if (!isFullscreen && total.y < -threshold) {
                                            triggered = true; onEnterFullscreen()
                                        } else if (isFullscreen && total.y > threshold) {
                                            triggered = true; onExitFullscreen()
                                        }
                                    }
                                    DragMode.NONE -> Unit
                                }
                            }
                            if (mode == DragMode.SCRUB) scrubPosition?.let { endScrub(it) } ?: run { scrubPosition = null }
                        }
                        else -> Unit
                    }
                }
            },
        )

        feedback?.let { DoubleTapSeekOverlay(it) }

        val buffering = ui.playbackState == Player.STATE_BUFFERING && ui.playWhenReady
        val ended = ui.playbackState == Player.STATE_ENDED || (ui.pausedAtEnd && (upNextCancelled || !autoplay || upNext == null))
        val showUpNext = ui.pausedAtEnd && autoplay && upNext != null && !upNextCancelled && ui.error == null

        // ---- controls
        AnimatedVisibility(
            visible = (controlsVisible || !ui.playWhenReady || ended) && !showUpNext && feedback == null && ui.error == null,
            enter = fadeIn(), exit = fadeOut(),
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))) {
                Row(
                    Modifier.fillMaxWidth().align(Alignment.TopStart).padding(horizontal = 4.dp, vertical = if (isFullscreen) 12.dp else 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = if (isFullscreen) onExitFullscreen else onCollapse) {
                        Icon(if (isFullscreen) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.KeyboardArrowDown, contentDescription = if (isFullscreen) "Exit full screen" else "Close player", tint = Color.White)
                    }
                    if (isFullscreen) {
                        Text(video?.title ?: ui.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    } else Spacer(Modifier.weight(1f))
                    Switch(
                        checked = autoplay, onCheckedChange = { onAutoplayChange(it); showControls() },
                        thumbContent = { Icon(if (autoplay) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(12.dp)) },
                        colors = SwitchDefaults.colors(checkedTrackColor = Color.White.copy(alpha = 0.5f), checkedThumbColor = Color.White, checkedIconColor = Color.Black),
                        modifier = Modifier.scale(0.75f),
                    )
                    val hasCaptions = ui.tracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT }
                    if (hasCaptions) IconButton(onClick = {
                        onCaptionsChosen(!ui.textEnabled, null)
                        showControls()
                    }) {
                        Icon(if (ui.textEnabled) Icons.Filled.ClosedCaption else Icons.Outlined.ClosedCaptionOff, contentDescription = "Captions", tint = Color.White)
                    }
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = Color.White) }
                }
                if (scrubPosition == null) {
                    Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircleButton(Icons.Filled.SkipPrevious, "Previous", 44.dp, enabled = ui.hasPrevious || ui.positionMs > 3_000) { player.seekToPrevious(); showControls() }
                        if (buffering) {
                            Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
                        } else {
                            val icon = when {
                                ended -> Icons.Filled.Replay
                                ui.playWhenReady -> Icons.Filled.Pause
                                else -> Icons.Filled.PlayArrow
                            }
                            CircleButton(icon, if (ui.playWhenReady) "Pause" else "Play", 64.dp) {
                                when {
                                    ended -> {
                                        player.seekTo(0); player.play(); upNextCancelled = false
                                    }
                                    player.playWhenReady -> player.pause()
                                    else -> {
                                        if (player.playbackState == Player.STATE_IDLE) player.prepare()
                                        player.play()
                                    }
                                }
                                showControls()
                            }
                        }
                        CircleButton(Icons.Filled.SkipNext, "Next", 44.dp, enabled = ui.hasNext) { onPlayNext(); showControls() }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().align(Alignment.BottomStart)
                        .padding(start = 16.dp, end = 4.dp, bottom = if (isFullscreen) 44.dp else 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${formatTime(scrubPosition ?: ui.positionMs)} / ${formatTime(ui.durationMs)}", color = Color.White, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = if (isFullscreen) onExitFullscreen else onEnterFullscreen) {
                        Icon(if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen, contentDescription = "Full screen", tint = Color.White)
                    }
                }
            }
        }

        // ---- seek bar (thin red line when controls are hidden in portrait)
        val barVisible = (controlsVisible || scrubPosition != null || !ui.playWhenReady) && !showUpNext && ui.error == null
        if (barVisible || !isFullscreen) {
            PlayerSeekBar(
                positionMs = scrubPosition ?: ui.positionMs,
                bufferedMs = ui.bufferedMs,
                durationMs = ui.durationMs,
                interactive = barVisible,
                scrubbing = scrubPosition != null,
                onScrubStart = { beginScrub(it) },
                onScrub = {
                    scrubPosition = it
                    preview.seekTo(it)
                },
                onScrubEnd = { endScrub(it) },
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(horizontal = if (isFullscreen) 16.dp else 0.dp)
                    .padding(bottom = if (isFullscreen) 20.dp else 0.dp),
            )
        }
        scrubPosition?.let { pos ->
            SeekPreviewBubble(
                positionMs = pos, durationMs = ui.durationMs, containerWidth = maxWidth, thumbnailUrl = video?.thumbnailUrl,
                onAttachTexture = { tv ->
                    previewView = tv
                    previewItem?.let { preview.begin(it, tv) }
                    preview.seekTo(pos)
                },
                onDetachTexture = { tv -> preview.end(tv); if (previewView === tv) previewView = null },
                modifier = Modifier.align(Alignment.BottomStart).padding(bottom = if (isFullscreen) 96.dp else 56.dp),
            )
        }

        // ---- status overlays
        if (buffering && !(controlsVisible || !ui.playWhenReady)) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        }
        if (boosted) {
            Row(
                Modifier.align(Alignment.TopCenter).padding(top = 16.dp).clip(RoundedCornerShape(16.dp))
                    .background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("2x", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Icon(Icons.Filled.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
        level?.let { l ->
            Column(
                Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(if (l.brightness) Icons.Filled.BrightnessMedium else Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = Color.White)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { l.value }, modifier = Modifier.width(96.dp), color = Color.White, trackColor = Color.White.copy(alpha = 0.3f))
                Text("${(l.value * 100).roundToInt()}%", color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
        if (showUpNext && upNext != null) {
            UpNextOverlay(next = upNext, onPlayNow = onPlayNext, onCancel = { upNextCancelled = true; showControls() })
        }
        ui.error?.let { error ->
            PlayerErrorOverlay(error = error, online = online, onRetry = onRetry, modifier = Modifier.fillMaxSize())
        }
    }

    if (showSettings) {
        PlayerSettingsSheet(player = player, ui = ui, onCaptionsChosen = onCaptionsChosen, onDismiss = { showSettings = false; showControls() })
    }
}

private class TapState {
    var lastTap = 0L
    var lastSide = 0
    var seekModeUntil = 0L
    var seekSide = 0
    var pendingSingle: Job? = null
}

@Composable
private fun CircleButton(icon: ImageVector, description: String, size: androidx.compose.ui.unit.Dp, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.size(size).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)),
    ) {
        Icon(icon, contentDescription = description, tint = if (enabled) Color.White else Color.White.copy(alpha = 0.35f), modifier = Modifier.size(size * 0.6f))
    }
}

@Composable
private fun PlayerErrorOverlay(error: PlaybackException, online: Boolean, onRetry: () -> Unit, modifier: Modifier) {
    val offline = !online || error.errorCode in PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED..PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    Column(
        modifier.background(Color.Black.copy(alpha = 0.85f)).padding(16.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (offline) Icon(Icons.Filled.WifiOff, contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
        Text(
            when {
                !online -> "You're offline"
                offline -> "Connection problem"
                error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "This video isn't available right now"
                else -> "Something went wrong while playing"
            },
            color = Color.White, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            if (!online) "Playback continues when you're back online." else "Tap retry to try again.",
            color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp),
        )
        Button(onClick = onRetry) { Text("Retry") }
    }
}

private fun currentBrightness(activity: Activity): Float {
    val attr = activity.window.attributes.screenBrightness
    if (attr in 0f..1f) return attr
    return try {
        Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
    } catch (_: Exception) {
        0.5f
    }
}

private fun setBrightness(activity: Activity, value: Float) {
    val lp = activity.window.attributes
    lp.screenBrightness = value
    activity.window.attributes = lp
}

/** Restores the system brightness when leaving the player. */
fun resetBrightness(activity: Activity) {
    val lp = activity.window.attributes
    if (lp.screenBrightness >= 0f) {
        lp.screenBrightness = -1f
        activity.window.attributes = lp
    }
}
