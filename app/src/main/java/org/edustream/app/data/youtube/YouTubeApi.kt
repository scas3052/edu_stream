package org.edustream.app.data.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.Instant

/** Thin client for the YouTube Data API v3. Only videos that may be embedded are returned. */
class YouTubeApi(private val http: OkHttpClient, private val apiKey: () -> String) {
    class ApiException(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun mostPopular(region: String, categoryId: String?): List<YtVideo> {
        fun params(category: String?) = buildMap<String, String> {
            put("part", PARTS)
            put("chart", "mostPopular")
            put("regionCode", region)
            put("maxResults", "30")
            if (category != null) put("videoCategoryId", category)
        }
        // Not every region has a chart for every category; fall back to the general chart.
        val root = try {
            get("videos", params(categoryId))
        } catch (e: ApiException) {
            if (categoryId == null) throw e else get("videos", params(null))
        }
        return parse(root)
    }

    suspend fun search(query: String, max: Int = 25): List<YtVideo> {
        val found = get(
            "search",
            mapOf(
                "part" to "snippet", "type" to "video", "videoEmbeddable" to "true", "safeSearch" to "strict",
                "maxResults" to max.toString(), "q" to query,
            ),
        )
        val ids = found["items"]?.jsonArray?.mapNotNull {
            it.jsonObject["id"]?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull
        }.orEmpty()
        return videos(ids)
    }

    /** A channel's latest uploads: 2 quota units, versus 100 for a search. */
    suspend fun channelUploads(channelId: String, max: Int = 12): List<YtVideo> {
        if (!channelId.startsWith("UC")) return emptyList()
        val root = get(
            "playlistItems",
            mapOf("part" to "contentDetails", "playlistId" to "UU" + channelId.substring(2), "maxResults" to max.toString()),
        )
        val ids = root["items"]?.jsonArray?.mapNotNull {
            it.jsonObject["contentDetails"]?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull
        }.orEmpty()
        return videos(ids)
    }

    suspend fun videos(ids: List<String>): List<YtVideo> {
        if (ids.isEmpty()) return emptyList()
        return parse(get("videos", mapOf("part" to PARTS, "id" to ids.take(50).joinToString(","))))
    }

    private suspend fun get(path: String, params: Map<String, String>): JsonObject = withContext(Dispatchers.IO) {
        val key = apiKey()
        if (key.isBlank()) throw ApiException("Add a YouTube API key first.")
        val url = "https://www.googleapis.com/youtube/v3/$path".toHttpUrl().newBuilder().apply {
            params.forEach { (name, value) -> addQueryParameter(name, value) }
            addQueryParameter("key", key)
        }.build()
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                val root = try {
                    json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                } catch (_: Exception) {
                    throw ApiException("Unexpected response from YouTube (HTTP ${resp.code}).")
                }
                if (!resp.isSuccessful) {
                    throw ApiException(root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull ?: "YouTube returned HTTP ${resp.code}.")
                }
                root
            }
        } catch (e: IOException) {
            throw ApiException("Can't reach YouTube. Check your connection.")
        }
    }

    private fun parse(root: JsonObject): List<YtVideo> = root["items"]?.jsonArray?.mapNotNull { item ->
        val o = item.jsonObject
        val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        if (o["status"]?.jsonObject?.get("embeddable")?.jsonPrimitive?.booleanOrNull == false) return@mapNotNull null
        val sn = o["snippet"]?.jsonObject ?: return@mapNotNull null
        if (sn["liveBroadcastContent"]?.jsonPrimitive?.contentOrNull == "upcoming") return@mapNotNull null
        val thumbs = sn["thumbnails"]?.jsonObject
        val thumb = listOf("high", "medium", "default").firstNotNullOfOrNull {
            thumbs?.get(it)?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
        } ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
        YtVideo(
            id = id,
            title = sn["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            channelId = sn["channelId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            channel = sn["channelTitle"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            thumbnail = thumb,
            categoryId = sn["categoryId"]?.jsonPrimitive?.contentOrNull,
            tags = sn["tags"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
            durationSec = o["contentDetails"]?.jsonObject?.get("duration")?.jsonPrimitive?.contentOrNull?.let { isoSeconds(it) },
            viewCount = o["statistics"]?.jsonObject?.get("viewCount")?.jsonPrimitive?.longOrNull,
            publishedAt = sn["publishedAt"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
        )
    }.orEmpty()

    private companion object {
        const val PARTS = "snippet,contentDetails,statistics,status"
        val ISO = Regex("""P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""")

        fun isoSeconds(iso: String): Long? {
            val m = ISO.matchEntire(iso) ?: return null
            val (d, h, min, s) = m.destructured
            val total = (d.toLongOrNull() ?: 0L) * 86_400L + (h.toLongOrNull() ?: 0L) * 3_600L + (min.toLongOrNull() ?: 0L) * 60L + (s.toLongOrNull() ?: 0L)
            return total.takeIf { it > 0 }
        }
    }
}
