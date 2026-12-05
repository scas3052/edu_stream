package org.edustream.app.ui.watch

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.edustream.app.AppGraph
import org.edustream.app.data.ApiError
import org.edustream.app.data.ApiResult
import org.edustream.app.data.Video
import org.edustream.app.ui.LocalGraph
import org.edustream.app.ui.LocalMainActivity
import org.edustream.app.ui.MainActivity
import org.edustream.app.ui.common.ErrorState
import org.edustream.app.ui.common.VideoThumbnail
import org.edustream.app.ui.common.formatTime
import org.edustream.app.ui.player.SeekPreviewEngine
import org.edustream.app.ui.player.VideoPlayer
import org.edustream.app.ui.player.rememberPlayerUiState
import org.edustream.app.ui.player.resetBrightness

data class WatchUi(
    val videoId: String,
    val video: Video? = null,
    val related: List<Video> = emptyList(),
    val detailsLoaded: Boolean = false,
    val error: ApiError? = null,
)

class WatchViewModel(private val graph: AppGraph, initialId: String) : ViewModel() {
    private val _ui = MutableStateFlow(WatchUi(initialId, video = graph.repository.video(initialId)))
    val ui: StateFlow<WatchUi> = _ui.asStateFlow()

    init {
        load(initialId)
    }

    /** Show another lesson on this screen (related video tapped, or autoplay moved on). */
    fun open(id: String) {
        if (id == _ui.value.videoId) return
        _ui.value = WatchUi(id, video = graph.repository.video(id))
        load(id)
    }

    fun retry() = load(_ui.value.videoId)

    private fun load(id: String) {
        viewModelScope.launch {
            if (graph.repository.videos().isEmpty()) graph.repository.loadCatalog()
            _ui.update { if (it.videoId == id && it.video == null) it.copy(video = graph.repository.video(id)) else it }
            when (val r = graph.repository.details(id)) {
                is ApiResult.Ok -> _ui.update { if (it.videoId == id) it.copy(video = r.value.video, related = r.value.related, detailsLoaded = true, error = null) else it }
                is ApiResult.Err -> _ui.update { if (it.videoId == id) it.copy(detailsLoaded = true, error = r.error) else it }
            }
        }
    }
}

@Composable
fun WatchScreen(videoId: String, onBack: () -> Unit) {
    val graph = LocalGraph.current
    val activity = LocalMainActivity.current
    val vm: WatchViewModel = viewModel(key = "watch") { WatchViewModel(graph, videoId) }
    val state by vm.ui.collectAsStateWithLifecycle()
    val player by activity.playerConnection.player.collectAsStateWithLifecycle()
    val inPip by activity.inPip.collectAsStateWithLifecycle()
    val online by graph.network.isOnline.collectAsStateWithLifecycle()
    val autoplay by graph.settings.autoplay.flow.collectAsStateWithLifecycle()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var forcedFullscreen by rememberSaveable { mutableStateOf(false) }
    val isFullscreen = isLandscape || forcedFullscreen
    var showShare by remember { mutableStateOf(false) }
    val preview = remember { SeekPreviewEngine(activity.applicationContext, graph.http.preview) }
    val view = LocalView.current

    DisposableEffect(Unit) {
        activity.setVideoOnScreen(true)
        onDispose {
            activity.setVideoOnScreen(false)
            activity.updatePip(false, null)
            graph.uiPresence.countdownOnScreen = false
            preview.release()
            resetBrightness(activity)
            showSystemBars(activity, true)
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // --- fullscreen & rotation (YouTube-like: the button locks landscape until the phone is turned, then follows the sensor)
    fun enterFullscreen() {
        forcedFullscreen = true
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    fun exitFullscreen() {
        forcedFullscreen = false
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == OrientationEventListener.ORIENTATION_UNKNOWN || !autoRotateOn(activity)) return
                val portrait = degrees < 25 || degrees > 335
                val landscape = degrees in 65..115 || degrees in 245..295
                when (activity.requestedOrientation) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> if (landscape) {
                        forcedFullscreen = false
                        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> if (portrait) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
    LaunchedEffect(isFullscreen, inPip) { showSystemBars(activity, !isFullscreen || inPip) }
    BackHandler(enabled = isFullscreen && !inPip) { exitFullscreen() }

    val p = player
    Column(Modifier.fillMaxSize().background(if (isFullscreen) Color.Black else MaterialTheme.colorScheme.background)) {
        val playerModifier = if (isFullscreen || inPip) Modifier.fillMaxSize() else Modifier.statusBarsPadding().fillMaxWidth().aspectRatio(16f / 9f)
        if (p == null) {
            Box(playerModifier.background(Color.Black), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
        } else {
            val ui = rememberPlayerUiState(p)
            val currentVideo = state.video
            val upNext = remember(ui.hasNext, ui.mediaId) {
                if (ui.hasNext && p.currentMediaItemIndex + 1 < p.mediaItemCount) graph.repository.video(p.getMediaItemAt(p.currentMediaItemIndex + 1).mediaId) else null
            }

            // start (or keep) playback of the lesson shown on this screen
            LaunchedEffect(p, state.videoId, state.detailsLoaded) {
                val v = state.video ?: return@LaunchedEffect
                if (p.currentMediaItem?.mediaId == v.id) {
                    if (p.playbackState == Player.STATE_IDLE) p.prepare()
                    return@LaunchedEffect
                }
                if (!state.detailsLoaded && v.streamUrl == null) return@LaunchedEffect
                if (!state.detailsLoaded && v.captions.isEmpty()) return@LaunchedEffect // wait briefly for captions / playback info
                val item = graph.mediaItems.create(v) ?: return@LaunchedEffect
                p.setMediaItem(item, graph.resumeStore.resumePositionFor(v.id))
                applyCaptionPreference(p, graph.settings.captionsOn.value, graph.settings.captionLanguage.value)
                p.prepare()
                p.play()
            }
            // follow the player when autoplay / "next" moves on from the lesson shown here (but never back to an old one)
            var previousPlayerId by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(ui.mediaId) {
                val now = ui.mediaId
                val before = previousPlayerId
                previousPlayerId = now
                if (now != null && before != null && before == state.videoId && now != state.videoId) vm.open(now)
            }
            LaunchedEffect(ui.isPlaying, ui.aspectRatio) { activity.updatePip(ui.isPlaying, ui.aspectRatio) }
            DisposableEffect(ui.isPlaying) {
                view.keepScreenOn = ui.isPlaying
                onDispose { view.keepScreenOn = false }
            }
            val countdown = ui.pausedAtEnd && autoplay && ui.hasNext && !inPip
            LaunchedEffect(countdown) { graph.uiPresence.countdownOnScreen = countdown }

            VideoPlayer(
                player = p,
                ui = ui,
                video = currentVideo,
                upNext = upNext,
                isFullscreen = isFullscreen,
                inPip = inPip,
                online = online,
                autoplay = autoplay,
                onAutoplayChange = { graph.settings.autoplay.set(it) },
                onEnterFullscreen = { enterFullscreen() },
                onExitFullscreen = { exitFullscreen() },
                onCollapse = onBack,
                onPlayNext = {
                    if (p.hasNextMediaItem()) {
                        p.seekToNextMediaItem()
                        p.play()
                    }
                },
                onRetry = {
                    if (state.error != null && !state.detailsLoaded) vm.retry()
                    p.prepare()
                    p.play()
                },
                onCaptionsChosen = { enabled, language ->
                    graph.settings.captionsOn.set(enabled)
                    language?.let { graph.settings.setCaptionLanguage(it) }
                    if (language == null) applyCaptionPreference(p, enabled, graph.settings.captionLanguage.value)
                },
                preview = preview,
                previewItem = remember(currentVideo) { currentVideo?.let { graph.mediaItems.create(it) } },
                modifier = playerModifier,
            )
        }

        if (!isFullscreen && !inPip) {
            WatchDetails(
                state = state,
                onShare = { showShare = true },
                onOpen = { vm.open(it) },
                onRetry = { vm.retry() },
            )
        }
    }

    if (showShare) {
        state.video?.let { v ->
            ShareDialog(
                video = v,
                positionMs = p?.currentPosition ?: 0L,
                timeParam = graph.settings.effectiveConfig().shareTimeParam,
                onDismiss = { showShare = false },
            )
        }
    }
}

@Composable
private fun WatchDetails(state: WatchUi, onShare: () -> Unit, onOpen: (String) -> Unit, onRetry: () -> Unit) {
    val graph = LocalGraph.current
    val progress by graph.resumeStore.entries.collectAsStateWithLifecycle()
    var expanded by remember(state.videoId) { mutableStateOf(false) }
    val v = state.video
    LazyColumn(Modifier.fillMaxSize()) {
        if (v == null) {
            item {
                if (state.error != null) ErrorState(state.error, onRetry = onRetry)
                else Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            return@LazyColumn
        }
        item {
            Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.animateContentSize().padding(12.dp)) {
                Text(v.title, style = MaterialTheme.typography.titleLarge, maxLines = if (expanded) 6 else 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(
                    listOfNotNull(v.category, v.author, v.durationMs?.let { formatTime(it) }, v.publishedAt).joinToString(" \u00b7 ") +
                        if (!expanded && v.description.isNotBlank()) "  ...more" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (expanded && v.description.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp)) {
                        Column {
                            Text(v.description, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(8.dp))
                            Text("Show less", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = v.shareUrl != null, onClick = onShare).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (v.shareUrl != null) "Share" else "No share link", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        if (state.related.isNotEmpty()) {
            item { Text("Up next", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 12.dp, top = 20.dp, bottom = 8.dp)) }
            items(state.related, key = { it.id }) { r ->
                Row(Modifier.fillMaxWidth().clickable { onOpen(r.id) }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    VideoThumbnail(r.thumbnailUrl, r.durationMs, progress[r.id]?.fraction, Modifier.width(160.dp).aspectRatio(16f / 9f), corner = 8)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(r.category, r.author).joinToString(" \u00b7 "), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        } else if (!state.detailsLoaded) {
            item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) } }
        }
    }
}

@Composable
private fun ShareDialog(video: Video, positionMs: Long, timeParam: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val seconds = positionMs / 1000
    var atTime by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share") },
        text = {
            Column {
                Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                if (seconds > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp).clickable { atTime = !atTime }) {
                        Checkbox(checked = atTime, onCheckedChange = { atTime = it })
                        Text("Start at ${formatTime(positionMs)}")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val link = shareLink(video.shareUrl ?: return@TextButton, if (atTime) seconds else null, timeParam)
                shareText(context, video.title, link)
                onDismiss()
            }) { Text("Share") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

fun shareLink(base: String, startSeconds: Long?, timeParam: String): String {
    if (startSeconds == null || startSeconds <= 0 || timeParam.isBlank()) return base
    return try {
        val uri = Uri.parse(base)
        val builder = uri.buildUpon().clearQuery()
        for (name in uri.queryParameterNames) if (name != timeParam) uri.getQueryParameters(name).forEach { builder.appendQueryParameter(name, it) }
        builder.appendQueryParameter(timeParam, startSeconds.toString()).build().toString()
    } catch (_: Exception) {
        base
    }
}

private fun shareText(context: Context, title: String, link: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, link)
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TITLE, title)
    }
    context.startActivity(Intent.createChooser(send, "Share video"))
}

private fun applyCaptionPreference(player: Player, on: Boolean, language: String) {
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !on)
        .setPreferredTextLanguage(if (on) language else null)
        .build()
}

private fun autoRotateOn(context: Context): Boolean =
    Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1

private fun showSystemBars(activity: MainActivity, show: Boolean) {
    val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
    if (show) {
        controller.show(WindowInsetsCompat.Type.systemBars())
    } else {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
    if (Build.VERSION.SDK_INT >= 28) {
        val lp = activity.window.attributes
        lp.layoutInDisplayCutoutMode = if (show) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
        else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        activity.window.attributes = lp
    }
}
