package org.edustream.app.ui.youtube

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.edustream.app.ui.LocalGraph

/** Watch page: YouTube's embedded player on top, the current feed below as "Up next". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YouTubePlayerScreen(videoId: String, onBack: () -> Unit) {
    val graph = LocalGraph.current
    var current by rememberSaveable { mutableStateOf(videoId) }
    val feed by graph.youtube.lastFeed.collectAsStateWithLifecycle()
    val fullscreen = rememberFullscreenState()
    val info = feed.firstOrNull { it.id == current }

    Box(Modifier.fillMaxSize()) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(info?.title ?: "YouTube", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                YouTubeEmbed(current, fullscreen, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp)) {
                    info?.let {
                        item {
                            Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                                Text(it.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    listOfNotNull(it.channel.ifBlank { null }, it.views).joinToString(" \u00b7 "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    val upNext = feed.filter { it.id != current }
                    if (upNext.isNotEmpty()) {
                        item {
                            Text("Up next", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                        }
                        items(upNext, key = { it.id }) { v -> YtCard(v) { current = v.id } }
                    }
                }
            }
        }
        FullscreenOverlay(fullscreen)
    }
}
