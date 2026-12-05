package org.edustream.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import coil.compose.AsyncImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.edustream.app.AppGraph
import org.edustream.app.data.ApiError
import org.edustream.app.data.ResumeStore
import org.edustream.app.data.Video
import org.edustream.app.data.VideoRepository.CatalogState
import org.edustream.app.ui.LocalGraph
import org.edustream.app.ui.LocalMainActivity
import org.edustream.app.ui.common.ErrorState
import org.edustream.app.ui.common.Logo
import org.edustream.app.ui.common.VideoThumbnail
import org.edustream.app.ui.common.formatTime
import org.edustream.app.ui.player.rememberPlayerUiState
import org.edustream.app.ui.theme.Surface2

data class HomeUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val videos: List<Video> = emptyList(),
    val categories: List<String> = emptyList(),
    val error: ApiError? = null,
    val totalCount: Int = 0,
)

class HomeViewModel(private val graph: AppGraph) : ViewModel() {
    val query = MutableStateFlow("")
    val category = MutableStateFlow<String?>(null)

    val ui: StateFlow<HomeUi> = combine(graph.repository.catalog, query, category) { c, q, cat ->
        when (c) {
            CatalogState.Idle, CatalogState.Loading -> HomeUi(loading = true)
            is CatalogState.Failed -> HomeUi(loading = false, error = c.error)
            is CatalogState.Ready -> {
                val needle = q.trim().lowercase()
                val filtered = c.videos.filter { v ->
                    (cat == null || v.category == cat) && (needle.isEmpty() ||
                        listOfNotNull(v.title, v.description, v.category, v.author).any { it.lowercase().contains(needle) })
                }
                HomeUi(loading = false, refreshing = c.refreshing, videos = filtered, categories = c.categories, totalCount = c.videos.size)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUi())

    init {
        // (re)load whenever the list is empty - first start, key change, connection change, ad blocker toggled
        viewModelScope.launch {
            graph.repository.catalog.collect { if (it is CatalogState.Idle) graph.repository.loadCatalog() }
        }
    }

    fun refresh(force: Boolean = true) {
        viewModelScope.launch { graph.repository.loadCatalog(force) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpenVideo: (String) -> Unit, onOpenSettings: () -> Unit, onChangeKey: () -> Unit) {
    val graph = LocalGraph.current
    val vm: HomeViewModel = viewModel { HomeViewModel(graph) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val category by vm.category.collectAsStateWithLifecycle()
    val progress by graph.resumeStore.entries.collectAsStateWithLifecycle()
    val online by graph.network.isOnline.collectAsStateWithLifecycle()
    var searching by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(online) {
        if (online && (ui.error == ApiError.Offline || ui.error is ApiError.Network)) vm.refresh()
    }

    Scaffold(
        topBar = {
            if (searching) {
                TopAppBar(
                    title = {
                        TextField(
                            value = query, onValueChange = { vm.query.value = it }, singleLine = true,
                            placeholder = { Text("Search lessons") },
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Surface2, unfocusedContainerColor = Surface2,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            ),
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    },
                    navigationIcon = {
                        IconButton(onClick = { searching = false; vm.query.value = "" }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            } else {
                TopAppBar(
                    title = { Logo() },
                    actions = {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, contentDescription = "Search") }
                        IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            }
        },
        bottomBar = { NowPlayingBar(onOpen = onOpenVideo) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                ui.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                ui.error != null -> ErrorState(ui.error!!, onRetry = { vm.refresh() }, onChangeKey = onChangeKey, modifier = Modifier.align(Alignment.Center))
                else -> PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = { vm.refresh() }) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        if (graph.settings.usingDemo) item { DemoBanner() }
                        if (ui.categories.size > 1) item {
                            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item { CategoryChip("All", category == null) { vm.category.value = null } }
                                items(ui.categories) { c -> CategoryChip(c, category == c) { vm.category.value = if (category == c) null else c } }
                            }
                        }
                        if (ui.videos.isEmpty()) item {
                            Text(
                                if (query.isNotBlank()) "No lessons match \"$query\"" else "No lessons in this category",
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp),
                            )
                        }
                        items(ui.videos, key = { it.id }) { v -> VideoCard(v, progress[v.id], onClick = { onOpenVideo(v.id) }) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DemoBanner() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Science, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            "Demo mode: sample lessons from a simulated backend that injects ads. Settings > Developer options > Ad blocker shows what was blocked.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun CategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Color.Black else MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        modifier = Modifier.clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color.White else Surface2)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

@Composable
private fun VideoCard(video: Video, resume: ResumeStore.Entry?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(bottom = 16.dp)) {
        VideoThumbnail(
            url = video.thumbnailUrl, durationMs = video.durationMs, progress = resume?.fraction,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).aspectRatio(16f / 9f),
        )
        Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) { Text((video.category ?: video.title).take(1).uppercase(), fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(video.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(video.category, video.author, video.durationMs?.let { formatTime(it) }).joinToString(" \u00b7 "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Small "now playing" bar while a lesson plays in the background. */
@Composable
private fun NowPlayingBar(onOpen: (String) -> Unit) {
    val activity = LocalMainActivity.current
    val player by activity.playerConnection.player.collectAsStateWithLifecycle()
    val p = player ?: return
    val ui = rememberPlayerUiState(p)
    val id = ui.mediaId ?: return
    if (ui.playbackState == Player.STATE_IDLE) return
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding()
            .clickable { onOpen(id) }.height(60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = p.mediaMetadata.artworkUri?.toString(), contentDescription = null,
            modifier = Modifier.width(96.dp).aspectRatio(16f / 9f).background(Surface2),
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(ui.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(ui.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = { if (p.isPlaying) p.pause() else p.play() }) {
            Icon(if (ui.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (ui.isPlaying) "Pause" else "Play")
        }
        IconButton(onClick = { p.stop(); p.clearMediaItems() }) { Icon(Icons.Filled.Close, contentDescription = "Close") }
    }
}
