package org.edustream.app.ui.youtube

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.edustream.app.data.YouTubeRepository
import org.edustream.app.data.YtVideo
import org.edustream.app.ui.LocalGraph
import org.edustream.app.ui.theme.Surface2

private val TOPICS = listOf("All", "Science", "Math", "History", "Coding", "Physics", "Biology", "English", "Geography")
private val LINK_ID = Regex("""(?:youtu\.be/|[?&]v=|/embed/|/shorts/|/live/)([A-Za-z0-9_-]{11})""")

/** The video ID in a pasted YouTube link, or null if [text] isn't a link. */
internal fun parseYouTubeLink(text: String): String? = LINK_ID.find(text.trim())?.groupValues?.get(1)

class YouTubeViewModel(private val repo: YouTubeRepository) : ViewModel() {
    data class Ui(
        val loading: Boolean = true,
        val videos: List<YtVideo> = emptyList(),
        val error: String? = null,
        val topic: String = TOPICS.first(),
        val query: String = "",
    )

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui
    private var job: Job? = null

    init {
        load()
        viewModelScope.launch { repo.apiKey.drop(1).collect { load(force = true) } }
    }

    fun load(topic: String = _ui.value.topic, query: String = _ui.value.query, force: Boolean = false) {
        job?.cancel()
        _ui.update { it.copy(loading = true, error = null, topic = topic, query = query) }
        job = viewModelScope.launch {
            val result = try {
                Result.success(
                    when {
                        repo.apiKey.value.isBlank() -> repo.starter(force)
                        query.isNotBlank() -> repo.search(query, force)
                        topic == TOPICS.first() -> repo.trending(force)
                        else -> repo.search("$topic lessons for students", force)
                    }.distinctBy { it.id },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure<List<YtVideo>>(e)
            }
            result.onSuccess { repo.lastFeed.value = it }
            _ui.update { s ->
                result.fold(
                    onSuccess = { v -> s.copy(loading = false, videos = v, error = if (v.isEmpty()) "No videos found." else null) },
                    onFailure = { e -> s.copy(loading = false, videos = emptyList(), error = e.message ?: "Couldn't load videos") },
                )
            }
        }
    }
}

/** A small YouTube-style home: topic chips, search, and a feed of cards that open the embedded player. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YouTubeHomeTab(onOpenVideo: (String) -> Unit, onOpenSettings: () -> Unit) {
    val graph = LocalGraph.current
    val vm: YouTubeViewModel = viewModel { YouTubeViewModel(graph.youtube) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val apiKey by graph.youtube.apiKey.collectAsStateWithLifecycle()
    var searching by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var showKeyDialog by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    fun submitSearch() {
        val q = draft.trim()
        if (q.isEmpty()) return
        val linkId = parseYouTubeLink(q)
        when {
            linkId != null -> onOpenVideo(linkId)
            apiKey.isBlank() -> showKeyDialog = true
            else -> vm.load(query = q)
        }
    }

    Scaffold(
        topBar = {
            if (searching) {
                TopAppBar(
                    title = {
                        TextField(
                            value = draft, onValueChange = { draft = it }, singleLine = true,
                            placeholder = { Text("Search YouTube or paste a link") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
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
                        IconButton(onClick = {
                            searching = false
                            draft = ""
                            if (ui.query.isNotBlank()) vm.load(query = "")
                        }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            } else {
                TopAppBar(
                    title = { Text("YouTube", fontWeight = FontWeight.Bold, fontSize = 20.sp) },
                    actions = {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, contentDescription = "Search") }
                        IconButton(onClick = { showKeyDialog = true }) { Icon(Icons.Filled.Key, contentDescription = "YouTube API key") }
                        IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (apiKey.isBlank()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "Showing a starter list. Add a YouTube Data API key to get trending videos, topics and search.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { showKeyDialog = true }) { Text("Add API key") }
                    }
                }
            } else {
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(TOPICS) { t ->
                            TopicChip(t, selected = ui.query.isBlank() && ui.topic == t) { vm.load(topic = t, query = "") }
                        }
                    }
                }
            }
            when {
                ui.loading -> item {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                ui.error != null -> item {
                    Column(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(ui.error.orEmpty(), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { vm.load(force = true) }) { Text("Try again") }
                    }
                }
                else -> items(ui.videos, key = { it.id }) { v -> YtCard(v) { onOpenVideo(v.id) } }
            }
        }
    }

    if (showKeyDialog) {
        KeyDialog(
            current = apiKey,
            onSave = { graph.youtube.setApiKey(it); showKeyDialog = false },
            onDismiss = { showKeyDialog = false },
        )
    }
}

@Composable
private fun TopicChip(label: String, selected: Boolean, onClick: () -> Unit) {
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
internal fun YtCard(video: YtVideo, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(bottom = 16.dp)) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp)).background(Surface2),
        ) {
            AsyncImage(model = video.thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            video.duration?.let {
                Text(
                    it, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
            Text(video.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(video.channel.ifBlank { null }, video.views).joinToString(" \u00b7 "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun KeyDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("YouTube Data API key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Create a key in Google Cloud Console (enable \"YouTube Data API v3\"). It is stored only on this device and used for this tab.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(value = text, onValueChange = { text = it.trim() }, singleLine = true, label = { Text("API key") })
                if (current.isNotBlank()) TextButton(onClick = { onSave("") }) { Text("Remove key") }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
