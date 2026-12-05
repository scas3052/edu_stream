package org.edustream.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.edustream.app.AppGraph
import org.edustream.app.data.ApiResult
import org.edustream.app.data.message
import org.edustream.app.data.title
import org.edustream.app.ui.LocalGraph

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperScreen(onBack: () -> Unit, onOpenAdBlocker: () -> Unit, onOpenYouTube: () -> Unit, onConnectionChanged: () -> Unit) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val demo by graph.settings.demoMode.flow.collectAsStateWithLifecycle()
    val saved by graph.settings.apiConfig.collectAsStateWithLifecycle()
    val adBlocking by graph.adGuard.enabled.collectAsStateWithLifecycle() // AdGuard
    var draft by remember(saved) { mutableStateOf(saved) }
    var message by remember { mutableStateOf<String?>(null) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Developer options") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())) {
            Header("Ad blocker")
            SwitchRow("Ad blocking", "Removes ads from API responses, video streams and outgoing requests", adBlocking) { graph.adGuard.setEnabled(it) }
            Row2("Ad blocker debug view", "What was blocked, self-test, learned sources, detection rules", onClick = onOpenAdBlocker)

            Header("YouTube")
            Row2("YouTube test", "Play any YouTube video in YouTube's official embedded player (its ads play as normal)", onClick = onOpenYouTube)

            Header("Demo mode")
            SwitchRow(
                "Demo mode",
                "Use the built-in demo backend (lessons with simulated ads) instead of your API. Switching asks for a key again.",
                demo || saved.baseUrl.isBlank(),
            ) {
                graph.settings.demoMode.set(it)
                graph.secureKeys.clear()
                graph.onConnectionChanged()
                onConnectionChanged()
            }

            Header("API connection")
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Base URL", draft.baseUrl, "https://videos.example.org/api/v1/") { draft = draft.copy(baseUrl = it.trim()) }
                Field("Video list path", draft.listPath, "videos") { draft = draft.copy(listPath = it.trim()) }
                Field("Video details path ({id} = video id, empty = none)", draft.detailPath, "videos/{id}") { draft = draft.copy(detailPath = it.trim()) }
                Field("Header that carries the key", draft.keyHeader, "X-API-Key") { draft = draft.copy(keyHeader = it.trim()) }
                Field("Key prefix (e.g. \"Bearer \")", draft.keyPrefix, "") { draft = draft.copy(keyPrefix = it) }
                Field("Or send the key as query parameter", draft.keyQueryParam, "api_key") { draft = draft.copy(keyQueryParam = it.trim()) }
                Field("Share link time parameter", draft.shareTimeParam, "t") { draft = draft.copy(shareTimeParam = it.trim()) }
                SwitchRow("Send key to media servers too", "Only if your video / image servers require the key", draft.sendKeyToMediaHosts) {
                    draft = draft.copy(sendKeyToMediaHosts = it)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val changedServer = draft.baseUrl != saved.baseUrl
                        graph.settings.setApiConfig(draft)
                        if (draft.baseUrl.isNotBlank() && changedServer) graph.settings.demoMode.set(false)
                        graph.onConnectionChanged()
                        message = "Saved."
                        if (changedServer) {
                            graph.secureKeys.clear()
                            onConnectionChanged()
                        }
                    }) { Text("Save") }
                    OutlinedButton(onClick = {
                        message = "Testing..."
                        scope.launch {
                            message = when (val r = graph.api.catalog()) {
                                is ApiResult.Ok -> "Connected: ${r.value.size} videos for the current key."
                                is ApiResult.Err -> "${r.error.title()}: ${r.error.message()}"
                            }
                        }
                    }) { Text("Test connection") }
                }
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(
                    "Defaults come from app/build.gradle.kts (DEFAULT_API_BASE_URL ...). Field names in responses are matched automatically; see README.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, placeholder: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true, label = { Text(label) },
        placeholder = { Text(placeholder) }, modifier = Modifier.fillMaxWidth(),
    )
}

/** Extra section inside the ad blocker's debug view: the demo backend's own log + an ad-traffic simulator. */
@Composable
fun AdBlockerDemoTools() {
    val graph = LocalGraph.current
    val hits by graph.mockBackend.adRequestsReceived.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var results by remember { mutableStateOf<List<Pair<String, Boolean>>?>(null) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Demo backend", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "Requests that actually reached the fake ad / tracking servers: ${hits.size}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "With ad blocking ON this stays at 0. Turn it OFF, browse and play a lesson, and watch it grow (and the ads appear).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            hits.take(6).forEach {
                Text(it.url, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { results = withContext(Dispatchers.IO) { simulateAdTraffic(graph) } } }) { Text("Simulate ad traffic") }
                TextButton(onClick = { graph.mockBackend.clearLog() }) { Text("Clear log") }
            }
            results?.let { list ->
                Text("Requests an ad SDK would make, sent through the app's real network stack:", style = MaterialTheme.typography.bodySmall)
                list.forEach { (url, stopped) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (stopped) Icons.Filled.Block else Icons.Filled.CheckCircle, contentDescription = null,
                            tint = if (stopped) Color(0xFFFF4E45) else Color(0xFF3DDC84), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text((if (stopped) "stopped  " else "allowed  ") + url, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun simulateAdTraffic(graph: AppGraph): List<Pair<String, Boolean>> {
    val http = graph.http
    val calls: List<Pair<String, OkHttpClient>> = listOf(
        "https://ads.adnet-demo.mock/vast?iu=/edu/science&correlator=[TIMESTAMP]" to http.other,
        "https://px.mtrk.mock/i.gif?e=imp&cid=991&cb=[CACHEBUSTER]" to http.images,
        "https://t.metricsbeam.mock/collect?ev=quartile&q=50" to http.other,
        "https://clk.adnet-demo.mock/c?cid=552" to http.other,
        "https://img.promo-cdn.mock/banners/snack.jpg" to http.images,
        "https://cdn.sponsorhub.mock/spots/snack/360p/ad_000.ts" to http.other,
        "https://media.edustream.mock/thumbs/sci-photosynthesis.jpg" to http.images,
    )
    return calls.map { (url, client) ->
        val stopped = try {
            client.newCall(Request.Builder().url(url).build()).execute().use { it.header("X-AdGuard") == "blocked" }
        } catch (_: Exception) {
            false
        }
        url to stopped
    }
}
