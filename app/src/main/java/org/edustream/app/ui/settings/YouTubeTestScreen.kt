package org.edustream.app.ui.settings

import android.annotation.SuppressLint
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

private data class YtResult(val id: String, val title: String, val channel: String, val thumbnail: String?)

private val youTubeHttp = OkHttpClient()
private val YT_ID = Regex("^[A-Za-z0-9_-]{11}$")
private val YT_URL_ID = Regex("""(?:youtu\.be/|[?&]v=|/embed/|/shorts/|/live/)([A-Za-z0-9_-]{11})""")

private fun parseYouTubeId(input: String): String? {
    val s = input.trim()
    if (YT_ID.matches(s)) return s
    return YT_URL_ID.find(s)?.groupValues?.get(1)
}

private suspend fun searchYouTube(query: String, apiKey: String): List<YtResult> = withContext(Dispatchers.IO) {
    val url = "https://www.googleapis.com/youtube/v3/search".toHttpUrl().newBuilder()
        .addQueryParameter("part", "snippet")
        .addQueryParameter("type", "video")
        .addQueryParameter("videoEmbeddable", "true")
        .addQueryParameter("maxResults", "15")
        .addQueryParameter("q", query)
        .addQueryParameter("key", apiKey)
        .build()
    youTubeHttp.newCall(Request.Builder().url(url).build()).execute().use { resp ->
        val root = Json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
        if (!resp.isSuccessful) {
            error(root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull ?: "HTTP ${resp.code}")
        }
        root["items"]?.jsonArray?.mapNotNull { item ->
            val o = item.jsonObject
            val id = o["id"]?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val sn = o["snippet"]?.jsonObject ?: return@mapNotNull null
            YtResult(
                id = id,
                title = sn["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                channel = sn["channelTitle"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                thumbnail = sn["thumbnails"]?.jsonObject?.get("medium")?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull,
            )
        }.orEmpty()
    }
}

private fun embedHtml(videoId: String) = """
    <html><body style="margin:0;background:#000">
    <iframe src="https://www.youtube.com/embed/$videoId?playsinline=1&rel=0&autoplay=1"
        style="position:absolute;top:0;left:0;width:100%;height:100%;border:0"
        allow="autoplay; encrypted-media; picture-in-picture; fullscreen" allowfullscreen
        referrerpolicy="strict-origin-when-cross-origin"></iframe>
    </body></html>
""".trimIndent()

/**
 * Developer test: plays a YouTube video in YouTube's own embedded player (WebView + official iframe embed).
 * YouTube's ads play as they normally do; the app's ad blocker is not involved. Search uses the YouTube Data API
 * with a key the tester types in (kept in memory only).
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeTestScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf("") }
    var videoId by rememberSaveable { mutableStateOf<String?>(null) }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<YtResult>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    fun exitFullscreen() {
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        fullscreenView = null
    }

    BackHandler(enabled = fullscreenView != null) { exitFullscreen() }

    Box(Modifier.fillMaxSize()) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text("YouTube test") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
                videoId?.let { id ->
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mediaPlaybackRequiresUserGesture = false
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                                        fullscreenView = view
                                        fullscreenCallback = callback
                                    }

                                    override fun onHideCustomView() {
                                        fullscreenView = null
                                        fullscreenCallback = null
                                    }
                                }
                            }
                        },
                        update = { web ->
                            if (web.tag != id) {
                                web.tag = id
                                // The package-name origin satisfies the embedded player's referrer requirement.
                                web.loadDataWithBaseURL("https://${context.packageName}", embedHtml(id), "text/html", "utf-8", null)
                            }
                        },
                        onRelease = { it.destroy() },
                    )
                }
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Plays through YouTube's official embedded player. YouTube's own ads play as normal; this app's ad blocker is not involved.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = input, onValueChange = { input = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("YouTube link or video ID") }, placeholder = { Text("https://youtu.be/M7lc1UVf-VE") },
                    )
                    Button(onClick = {
                        val id = parseYouTubeId(input)
                        if (id == null) status = "That doesn't look like a YouTube link or video ID." else { status = null; videoId = id }
                    }) { Text("Play") }

                    Header("Search (optional)")
                    Text(
                        "Needs a YouTube Data API v3 key (Google Cloud Console). It is kept in memory only and never saved.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = apiKey, onValueChange = { apiKey = it.trim() }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("YouTube Data API key") },
                    )
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Search for") }, placeholder = { Text("photosynthesis lesson") },
                    )
                    Button(onClick = {
                        if (apiKey.isBlank() || query.isBlank()) {
                            status = "Enter an API key and a search term."
                        } else {
                            status = "Searching..."
                            scope.launch {
                                try {
                                    results = searchYouTube(query.trim(), apiKey)
                                    status = if (results.isEmpty()) "No results." else null
                                } catch (e: Exception) {
                                    results = emptyList()
                                    status = "Search failed: ${e.message}"
                                }
                            }
                        }
                    }) { Text("Search") }
                    status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

                    results.forEach { r ->
                        Row(
                            Modifier.fillMaxWidth().clickable { input = r.id; videoId = r.id }.padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AsyncImage(
                                model = r.thumbnail, contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.width(120.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(r.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(r.channel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        fullscreenView?.let { v ->
            AndroidView(factory = { v }, modifier = Modifier.fillMaxSize().background(Color.Black))
        }
    }
}
