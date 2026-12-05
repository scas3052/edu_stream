package org.edustream.app.ui.youtube

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.edustream.app.data.youtube.YtVideo
import org.edustream.app.data.youtube.subtitle
import org.edustream.app.ui.LocalGraph

/** Watch page: YouTube's embedded player on top, then "Up next" recommended from the watch history. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YouTubePlayerScreen(videoId: String, onBack: () -> Unit) {
    val repo = LocalGraph.current.youtube
    val context = LocalContext.current
    var current by rememberSaveable { mutableStateOf(videoId) }
    var video by remember { mutableStateOf<YtVideo?>(null) }
    var upNext by remember { mutableStateOf<List<YtVideo>>(emptyList()) }
    var loadingNext by remember { mutableStateOf(false) }
    var detailsError by remember { mutableStateOf<String?>(null) }
    var playerError by remember { mutableStateOf<String?>(null) }
    val fullscreen = rememberFullscreenState()
    val watchUrl = "https://www.youtube.com/watch?v=$current"

    LaunchedEffect(current) {
        video = null
        upNext = emptyList()
        detailsError = null
        playerError = null
        loadingNext = true
        val v = try {
            repo.video(current)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            detailsError = e.message ?: "Couldn't load the video details."
            null
        }
        video = v
        if (v != null) {
            repo.history.record(v)
            upNext = try {
                repo.upNext(v)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        loadingNext = false
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(video?.title ?: "YouTube", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                YouTubeEmbed(current, fullscreen, Modifier.fillMaxWidth().aspectRatio(16f / 9f), onError = { playerError = it })
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp)) {
                    item {
                        Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            video?.let { v ->
                                Text(v.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(v.subtitle(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            playerError?.let {
                                Text("The player couldn't load: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            detailsError?.let {
                                Text("YouTube said: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            Text(
                                "If the video stays black, it may not allow embedding. Use Open in YouTube to watch it there.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                OutlinedButton(onClick = {
                                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(Intent.EXTRA_TEXT, "${video?.title.orEmpty()}\n$watchUrl".trim())
                                    context.startActivity(Intent.createChooser(send, "Share"))
                                }) {
                                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text("  Share")
                                }
                                // like, comment and subscribe need a signed-in YouTube account: do those in the YouTube app
                                OutlinedButton(onClick = {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(watchUrl)))
                                    } catch (_: ActivityNotFoundException) {
                                        // no app can open the link
                                    }
                                }) {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text("  Open in YouTube")
                                }
                            }
                        }
                    }
                    item {
                        Text(
                            "Up next", style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                    if (loadingNext) {
                        item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                    }
                    items(upNext, key = { it.id }) { v -> YtCard(v) { current = v.id } }
                }
            }
        }
        FullscreenBackHandler(fullscreen)
    }
}
