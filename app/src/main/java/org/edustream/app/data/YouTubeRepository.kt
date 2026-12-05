package org.edustream.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class YtVideo(
    val id: String,
    val title: String,
    val channel: String,
    val thumbnail: String,
    val duration: String? = null,
    val views: String? = null,
)

/**
 * Feed for the "YouTube" home tab (a developer test of the embedded YouTube player). It uses its own plain HTTP
 * client: the YouTube Data API and thumbnails are not part of the lesson backend. Without an API key it falls back
 * to a small starter list resolved through YouTube's public oEmbed endpoint; entries that can't be embedded are dropped.
 */
class YouTubeRepository(context: Context) {
    private val prefs = context.getSharedPreferences("youtube_prefs", Context.MODE_PRIVATE)
    private val http = OkHttpClient()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cache = ConcurrentHashMap<String, List<YtVideo>>()

    private val _apiKey = MutableStateFlow(prefs.getString(KEY_PREF, "").orEmpty())
    val apiKey: StateFlow<String> = _apiKey

    /** The videos currently shown on the tab; the player screen uses them as "Up next". */
    val lastFeed = MutableStateFlow<List<YtVideo>>(emptyList())

    fun setApiKey(key: String) {
        val k = key.trim()
        prefs.edit().putString(KEY_PREF, k).apply()
        cache.clear()
        _apiKey.value = k
    }

    suspend fun trending(force: Boolean = false): List<YtVideo> = cached("trending", force) {
        val region = Locale.getDefault().country.ifBlank { "US" }
        fun url(withCategory: Boolean) = api("videos").newBuilder()
            .addQueryParameter("part", DETAIL_PARTS)
            .addQueryParameter("chart", "mostPopular")
            .addQueryParameter("regionCode", region)
            .addQueryParameter("maxResults", "30")
            .apply { if (withCategory) addQueryParameter("videoCategoryId", EDUCATION_CATEGORY) }
            .addQueryParameter("key", _apiKey.value)
            .build()
        // Not every region has an "Education" chart; fall back to the general chart.
        val root = try {
            getJson(url(withCategory = true))
        } catch (_: ApiException) {
            getJson(url(withCategory = false))
        }
        parseVideos(root)
    }

    suspend fun search(query: String, force: Boolean = false): List<YtVideo> = cached("search:$query", force) {
        val found = getJson(
            api("search").newBuilder()
                .addQueryParameter("part", "snippet")
                .addQueryParameter("type", "video")
                .addQueryParameter("videoEmbeddable", "true")
                .addQueryParameter("safeSearch", "strict")
                .addQueryParameter("maxResults", "25")
                .addQueryParameter("q", query)
                .addQueryParameter("key", _apiKey.value)
                .build(),
        )
        val ids = found["items"]?.jsonArray?.mapNotNull {
            it.jsonObject["id"]?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull
        }.orEmpty()
        if (ids.isEmpty()) {
            emptyList()
        } else {
            // search.list has no duration / view count, so fetch them with one cheap videos.list call
            val details = getJson(
                api("videos").newBuilder()
                    .addQueryParameter("part", DETAIL_PARTS)
                    .addQueryParameter("id", ids.joinToString(","))
                    .addQueryParameter("key", _apiKey.value)
                    .build(),
            )
            parseVideos(details)
        }
    }

    suspend fun starter(force: Boolean = false): List<YtVideo> = cached("starter", force) {
        coroutineScope {
            STARTER_IDS.map { id -> async(Dispatchers.IO) { oEmbed(id) } }.awaitAll().filterNotNull()
        }
    }

    private suspend fun cached(key: String, force: Boolean, load: suspend () -> List<YtVideo>): List<YtVideo> {
        if (!force) cache[key]?.let { return it }
        return withContext(Dispatchers.IO) { load() }.also { cache[key] = it }
    }

    private fun api(path: String): HttpUrl = "https://www.googleapis.com/youtube/v3/$path".toHttpUrl()

    private class ApiException(message: String) : Exception(message)

    private fun getJson(url: HttpUrl): JsonObject =
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            val root = try {
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            } catch (_: Exception) {
                throw ApiException("Unexpected response from YouTube (HTTP ${resp.code})")
            }
            if (!resp.isSuccessful) {
                throw ApiException(root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull ?: "YouTube returned HTTP ${resp.code}")
            }
            root
        }

    private fun parseVideos(root: JsonObject): List<YtVideo> = root["items"]?.jsonArray?.mapNotNull { item ->
        val o = item.jsonObject
        if (o["status"]?.jsonObject?.get("embeddable")?.jsonPrimitive?.contentOrNull == "false") return@mapNotNull null
        val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val sn = o["snippet"]?.jsonObject ?: return@mapNotNull null
        val thumbs = sn["thumbnails"]?.jsonObject
        val thumb = listOf("high", "medium", "default").firstNotNullOfOrNull {
            thumbs?.get(it)?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
        } ?: thumbnailFor(id)
        YtVideo(
            id = id,
            title = sn["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            channel = sn["channelTitle"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            thumbnail = thumb,
            duration = o["contentDetails"]?.jsonObject?.get("duration")?.jsonPrimitive?.contentOrNull?.let { isoDuration(it) },
            views = o["statistics"]?.jsonObject?.get("viewCount")?.jsonPrimitive?.longOrNull?.let { viewsText(it) },
        )
    }.orEmpty()

    private fun oEmbed(id: String): YtVideo? {
        val url = "https://www.youtube.com/oembed".toHttpUrl().newBuilder()
            .addQueryParameter("url", "https://www.youtube.com/watch?v=$id")
            .addQueryParameter("format", "json")
            .build()
        return try {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                YtVideo(
                    id = id,
                    title = o["title"]?.jsonPrimitive?.contentOrNull ?: return null,
                    channel = o["author_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    thumbnail = thumbnailFor(id),
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val KEY_PREF = "api_key"
        const val DETAIL_PARTS = "snippet,contentDetails,statistics,status"
        const val EDUCATION_CATEGORY = "27"

        // Public, embeddable talks and lessons. Anything that has been removed or can't be embedded is skipped at load time.
        val STARTER_IDS = listOf(
            "aircAruvnKk", "fNk_zzaMoSs", "WUvTyaaNkzM", "rfscVS0vtbw", "PkZNo7MFNFg", "arj7oStGLkU",
            "H14bBuluwB8", "Ks-_Mh1QhMc", "UF8uR6Z6KLc", "iCvmsMzlF7o", "M7lc1UVf-VE", "YE7VzlLtp-4",
        )

        fun thumbnailFor(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

        val ISO = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""")

        fun isoDuration(iso: String): String? {
            val m = ISO.matchEntire(iso) ?: return null
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val s = m.groupValues[3].toIntOrNull() ?: 0
            if (h + min + s == 0) return null
            return if (h > 0) "%d:%02d:%02d".format(h, min, s) else "%d:%02d".format(min, s)
        }

        fun viewsText(n: Long): String = when {
            n >= 1_000_000_000 -> String.format(Locale.US, "%.1fB views", n / 1e9)
            n >= 1_000_000 -> String.format(Locale.US, "%.1fM views", n / 1e6)
            n >= 1_000 -> String.format(Locale.US, "%.1fK views", n / 1e3)
            else -> "$n views"
        }
    }
}
