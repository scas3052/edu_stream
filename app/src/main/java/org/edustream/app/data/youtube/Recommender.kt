package org.edustream.app.data.youtube

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Content-based recommendations from the on-device watch history. Every watched video votes for its channel,
 * category and keywords (title words and tags), with a vote that halves every two weeks. Candidates are then scored
 * against that profile, already-watched videos are dropped, and no channel is allowed to fill the top of the feed.
 */
object Recommender {
    private const val HALF_LIFE_DAYS = 14.0
    private const val DAY_MS = 86_400_000.0
    private const val MAX_PER_CHANNEL = 3
    private const val MAX_TAGS = 10

    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "how", "what", "why", "you", "your", "from", "this", "that", "are", "was", "all",
        "can", "not", "but", "has", "have", "into", "out", "our", "about", "video", "videos", "official", "full", "new",
        "best", "part", "episode", "lesson", "lessons", "class", "channel", "youtube", "subscribe", "free", "2020",
        "2021", "2022", "2023", "2024", "2025", "2026",
    )

    class Profile(
        val channels: Map<String, Double>,
        val categories: Map<String, Double>,
        val keywords: Map<String, Double>,
    ) {
        fun isEmpty() = channels.isEmpty() && keywords.isEmpty()
        fun topChannels(n: Int): List<String> = channels.entries.sortedByDescending { it.value }.take(n).map { it.key }
        fun topKeywords(n: Int): List<String> = keywords.entries.sortedByDescending { it.value }.take(n).map { it.key }
    }

    fun tokens(video: YtVideo): Set<String> {
        val out = LinkedHashSet<String>()
        for (text in listOf(video.title) + video.tags.take(MAX_TAGS)) {
            for (raw in text.lowercase().split(SPLIT)) {
                if (raw.length >= 3 && raw !in STOP_WORDS && !raw.all { it.isDigit() }) out.add(raw)
            }
        }
        return out
    }

    fun profile(history: List<HistoryEntry>, nowMs: Long): Profile {
        val channels = HashMap<String, Double>()
        val categories = HashMap<String, Double>()
        val keywords = HashMap<String, Double>()
        for (entry in history) {
            val ageDays = max(0.0, (nowMs - entry.watchedAt) / DAY_MS)
            val weight = exp(-ln(2.0) * ageDays / HALF_LIFE_DAYS)
            val v = entry.video
            if (v.channelId.isNotBlank()) channels.add(v.channelId, weight)
            v.categoryId?.let { categories.add(it, weight) }
            for (t in tokens(v)) keywords.add(t, weight)
        }
        return Profile(channels, categories, keywords)
    }

    fun rank(candidates: List<YtVideo>, profile: Profile, exclude: Set<String>, nowMs: Long): List<YtVideo> {
        val maxChannel = profile.channels.values.maxOrNull() ?: 1.0
        val maxCategory = profile.categories.values.maxOrNull() ?: 1.0
        val maxKeyword = profile.keywords.values.maxOrNull() ?: 1.0
        val ranked = candidates
            .filter { it.id !in exclude }
            .distinctBy { it.id }
            .map { v ->
                val channel = (profile.channels[v.channelId] ?: 0.0) / maxChannel
                val category = v.categoryId?.let { (profile.categories[it] ?: 0.0) / maxCategory } ?: 0.0
                var keywordSum = 0.0
                for (t in tokens(v)) keywordSum += (profile.keywords[t] ?: 0.0) / maxKeyword
                val keyword = min(1.0, keywordSum / 3.0)
                val popularity = (v.viewCount?.let { log10(it + 1.0) } ?: 0.0) / 10.0
                val freshness = v.publishedAt?.let { exp(-max(0.0, (nowMs - it) / DAY_MS) / 365.0) } ?: 0.0
                v to (3.0 * channel + 1.5 * category + 4.0 * keyword + 0.5 * popularity + 0.3 * freshness)
            }
            .sortedByDescending { it.second }
            .map { it.first }
        return limitPerChannel(ranked)
    }

    private fun limitPerChannel(ranked: List<YtVideo>): List<YtVideo> {
        val counts = HashMap<String, Int>()
        val first = ArrayList<YtVideo>()
        val overflow = ArrayList<YtVideo>()
        for (v in ranked) {
            val n = counts[v.channelId] ?: 0
            if (n < MAX_PER_CHANNEL) {
                first.add(v)
                counts[v.channelId] = n + 1
            } else {
                overflow.add(v)
            }
        }
        return first + overflow
    }

    private fun MutableMap<String, Double>.add(key: String, weight: Double) {
        this[key] = (this[key] ?: 0.0) + weight
    }
}
