package org.edustream.adguard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import org.edustream.adguard.AdGuard
import org.edustream.adguard.learn.LearnedEntry
import org.edustream.adguard.selftest.SelfTestResult
import org.edustream.adguard.stats.AdGuardEvent
import org.edustream.adguard.stats.Layer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Green = Color(0xFF3DDC84)
private val Red = Color(0xFFFF4E45)

/**
 * Debug / admin view: on-off switch, what was blocked in each layer, built-in self-test, learned sources,
 * rules version and update, and an event log. [extra] lets the host app add its own section (e.g. demo-mode tools).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdGuardDebugScreen(guard: AdGuard, onBack: () -> Unit, extra: (@Composable () -> Unit)? = null) {
    val enabled by guard.enabled.collectAsStateWithLifecycle()
    val counters by guard.stats.counters.collectAsStateWithLifecycle()
    val events by guard.stats.events.collectAsStateWithLifecycle()
    val learned by guard.knowledge.entries.collectAsStateWithLifecycle()
    val rules by guard.rulesInfo.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var testResults by remember { mutableStateOf<List<SelfTestResult>?>(null) }
    var testing by remember { mutableStateOf(false) }
    var layerFilter by remember { mutableStateOf<Layer?>(null) }
    var rulesUrl by remember { mutableStateOf("") }
    var rulesMessage by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ad blocker") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Section {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Ad blocking", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (enabled) "On - responses, requests and streams are cleaned" else "Off - everything passes through untouched",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = enabled, onCheckedChange = { guard.setEnabled(it) })
                    }
                }
            }
            item {
                Section(title = "What was blocked") {
                    Stat("Ad items removed from API responses", "${counters.adItemsRemoved}", "in ${counters.responsesCleaned} responses; ${counters.responsesUnchanged} ad-free responses passed unchanged")
                    Stat("Ad / tracking requests stopped", "${counters.requestsBlocked}", "${counters.vastNeutralized} ad documents replaced with empty ones")
                    Stat("Ad segments removed from streams", "${counters.streamSegmentsRemoved}", "%.0f s of ads in %d playlists; %d ad markers removed".format(counters.streamAdSecondsRemoved, counters.playlistsCleaned, counters.streamMarkersRemoved))
                    Stat("Ads skipped during playback", "${counters.playbackSkips}", "%.0f s skipped by the safety net".format(counters.playbackSecondsSkipped))
                    Stat("Fail-safe / errors", "${counters.failSafeActivations} / ${counters.errorsPassedThrough}", "errors never block content: the original is passed through")
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { guard.resetCounters() }) { Text("Reset counters") }
                    }
                }
            }
            item {
                Section(title = "Self-test") {
                    Text(
                        "Simulates ads in API responses, ad and tracking requests, and ad segments in HLS/DASH streams, and checks that ad-free content passes unchanged. Runs in a sandbox.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(enabled = !testing, onClick = {
                        testing = true
                        scope.launch {
                            testResults = withContext(Dispatchers.Default) { guard.runSelfTest() }
                            testing = false
                        }
                    }) {
                        if (testing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Run self-test")
                    }
                    testResults?.let { results ->
                        val passed = results.count { it.passed }
                        Spacer(Modifier.height(8.dp))
                        Text("$passed of ${results.size} checks passed", fontWeight = FontWeight.SemiBold, color = if (passed == results.size) Green else Red)
                        results.groupBy { it.layer }.forEach { (layer, list) ->
                            Spacer(Modifier.height(6.dp))
                            Text(layer, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            list.forEach { TestRow(it) }
                        }
                    }
                }
            }
            if (extra != null) item { extra() }
            item {
                Section(title = "Learned ad sources (${learned.size})") {
                    if (learned.isEmpty()) {
                        Text("Nothing learned yet. Sources identified with high confidence are remembered here and blocked next time.", style = MaterialTheme.typography.bodySmall)
                    }
                    learned.take(50).forEach { LearnedRow(it) { guard.knowledge.forget(it) } }
                    if (learned.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = { guard.knowledge.clear() }) { Text("Forget all") }
                        }
                    }
                }
            }
            item {
                Section(title = "Detection rules") {
                    Text("Version ${rules.version} (${rules.source}${if (rules.updated.isNotEmpty()) ", ${rules.updated}" else ""})", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = rulesUrl, onValueChange = { rulesUrl = it }, singleLine = true,
                        label = { Text("Rules file URL (https://...)") }, modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = rulesUrl.startsWith("https://"), onClick = {
                            scope.launch {
                                rulesMessage = withContext(Dispatchers.IO) {
                                    try {
                                        val info = guard.updateRulesFrom(rulesUrl.trim())
                                        "Updated to version ${info.version}"
                                    } catch (e: Exception) {
                                        "Not updated: ${e.message}"
                                    }
                                }
                            }
                        }) { Text("Download & apply") }
                        OutlinedButton(onClick = { guard.resetRules(); rulesMessage = "Back to the built-in rules" }) { Text("Reset") }
                    }
                    rulesMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
                }
            }
            item {
                Text("Event log", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                    FilterChip(selected = layerFilter == null, onClick = { layerFilter = null }, label = { Text("All") })
                    listOf(Layer.RESPONSE to "API", Layer.REQUEST to "Requests", Layer.STREAM to "Streams", Layer.PLAYBACK to "Playback").forEach { (l, label) ->
                        FilterChip(selected = layerFilter == l, onClick = { layerFilter = if (layerFilter == l) null else l }, label = { Text(label) })
                    }
                }
            }
            val shown = events.filter { layerFilter == null || it.layer == layerFilter }
            if (shown.isEmpty()) item { Text("No events yet - browse and play some lessons.", style = MaterialTheme.typography.bodySmall) }
            items(shown.take(200), key = { it.id }) { EventRow(it) }
        }
    }
}

@Composable
private fun Section(title: String? = null, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
            }
            content()
        }
    }
}

@Composable
private fun Stat(label: String, value: String, sub: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TestRow(r: SelfTestResult) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (r.passed) Icons.Filled.CheckCircle else Icons.Filled.Error, contentDescription = if (r.passed) "Passed" else "Failed",
                tint = if (r.passed) Green else Red, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(r.name, style = MaterialTheme.typography.bodyMedium)
        }
        if (open || !r.passed) r.details.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 26.dp))
        }
    }
}

@Composable
private fun LearnedRow(e: LearnedEntry, onForget: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("${e.kind.name.lowercase()}: ${e.value}", fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(e.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onForget) { Text("Forget") }
    }
}

private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

@Composable
private fun EventRow(e: AdGuardEvent) {
    var open by remember { mutableStateOf(false) }
    val color = when (e.layer) {
        Layer.RESPONSE -> Color(0xFF5AB0FF)
        Layer.REQUEST -> Color(0xFFFFB347)
        Layer.STREAM -> Color(0xFFC58CFF)
        Layer.PLAYBACK -> Green
        Layer.SYSTEM -> Color(0xFFAAAAAA)
    }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(timeFormat.format(Date(e.timeMs)), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(e.title, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) 4 else 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            e.score?.let { Text("%.1f".format(it), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (e.target.isNotEmpty()) {
            Text(e.target, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp))
        }
        if (open) e.details.forEach {
            Text("\u2022 $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 16.dp, top = 2.dp))
        }
        HorizontalDivider(Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    }
}
