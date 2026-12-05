package org.edustream.app.data.youtube

import android.content.Context
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import org.edustream.app.data.SecureKeyStore
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Feeds for the YouTube tab: trending, topics, search and "For you" (recommended from the watch history).
 * The API key is entered in the app and stored encrypted on the device. Results are cached for 30 minutes to keep
 * within the Data API's daily quota (a search costs 100 units; the daily default is 10,000).
 */
class YouTubeRepository(context: Context) {
    private val keyStore = SecureKeyStore(context, prefsName = "youtube_secure", alias = "edustream_youtube_api_key")
    private val _apiKey = MutableStateFlow(keyStore.apiKey().orEmpty())
    val apiKey: StateFlow<String> = _apiKey

    val history = WatchHistory(context)

    private val api = YouTubeApi(OkHttpClient()) { _apiKey.value }
    private val known = ConcurrentHashMap<String, YtVideo>()
    private val cache = ConcurrentHashMap<String, Cached>()

    private class Cached(val at: Long, val videos: List<YtVideo>)

    fun setApiKey(key: String) {
        val k = key.trim()
        if (k.isEmpty()) keyStore.clear() else keyStore.save(k)
        cache.clear()
        _apiKey.value = k
    }

    suspend fun trending(force: Boolean = false): List<YtVideo> =
        cached("trending", force) { api.mostPopular(region(), null) }

    suspend fun learn(force: Boolean = false): List<YtVideo> =
        cached("learn", force) { api.mostPopular(region(), EDUCATION_CATEGORY) }

    suspend fun topic(name: String, force: Boolean = false): List<YtVideo> =
        cached("topic:$name", force) { api.search("$name lessons for students") }

    suspend fun search(query: String, force: Boolean = false): List<YtVideo> =
        cached("search:$query", force) { api.search(query) }

    fun watched(): List<YtVideo> = history.entries.value.map { it.video }

    /** Recommended from the watch history; trending until there is some history. */
    suspend fun forYou(force: Boolean = false): List<YtVideo> {
        val entries = history.entries.value
        if (entries.isEmpty()) return trending(force)
        return cached("foryou:${entries.size}:${entries.first().video.id}", force) {
            val now = System.currentTimeMillis()
            val profile = Recommender.profile(entries, now)
            val pool = LinkedHashMap<String, YtVideo>()
            coroutineScope {
                val jobs = profile.topChannels(2).map { channel ->
                    async { runCatching { api.channelUploads(channel, 12) }.getOrDefault(emptyList()) }
                } + async {
                    val words = profile.topKeywords(3).joinToString(" ")
                    if (words.isBlank()) emptyList<YtVideo>() else runCatching { api.search(words, 20) }.getOrDefault(emptyList())
                } + async { runCatching { trending(force) }.getOrDefault(emptyList()) }
                jobs.awaitAll().flatten().forEach { pool.putIfAbsent(it.id, it) }
            }
            val ranked = Recommender.rank(pool.values.toList(), profile, entries.map { it.video.id }.toSet(), now)
            // every source failed (bad key, no quota, offline): surface the real error
            ranked.ifEmpty { trending(force) }
        }
    }

    /** "Up next" for the video being watched: its channel's uploads and similar videos, ranked by the watch history. */
    suspend fun upNext(current: YtVideo): List<YtVideo> {
        val entries = history.entries.value
        return cached("upnext:${current.id}:${entries.size}", false) {
            val now = System.currentTimeMillis()
            val profile = Recommender.profile(listOf(HistoryEntry(current, now)) + entries, now)
            val words = Recommender.tokens(current).take(4).joinToString(" ").ifBlank { current.title }
            val pool = LinkedHashMap<String, YtVideo>()
            coroutineScope {
                val jobs = listOf(
                    async { runCatching { api.channelUploads(current.channelId, 10) }.getOrDefault(emptyList()) },
                    async { runCatching { api.search(words, 20) }.getOrDefault(emptyList()) },
                )
                jobs.awaitAll().flatten().forEach { pool.putIfAbsent(it.id, it) }
            }
            Recommender.rank(pool.values.toList(), profile, setOf(current.id), now)
        }
    }

    suspend fun video(id: String): YtVideo {
        known[id]?.let { return it }
        val v = api.videos(listOf(id)).firstOrNull() ?: throw YouTubeApi.ApiException("This video isn't available.")
        known[id] = v
        return v
    }

    private suspend fun cached(key: String, force: Boolean, load: suspend () -> List<YtVideo>): List<YtVideo> {
        val now = System.currentTimeMillis()
        if (!force) cache[key]?.let { if (now - it.at < TTL_MS) return it.videos }
        val result = load()
        result.forEach { known[it.id] = it }
        cache[key] = Cached(now, result)
        return result
    }

    private fun region(): String = Locale.getDefault().country.ifBlank { "US" }

    private companion object {
        const val TTL_MS = 30 * 60 * 1000L
        const val EDUCATION_CATEGORY = "27"
    }
}
