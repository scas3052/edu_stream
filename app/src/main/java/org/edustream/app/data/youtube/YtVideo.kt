package org.edustream.app.data.youtube

import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
data class YtVideo(
    val id: String,
    val title: String,
    val channelId: String,
    val channel: String,
    val thumbnail: String = "",
    val categoryId: String? = null,
    val tags: List<String> = emptyList(),
    val durationSec: Long? = null,
    val viewCount: Long? = null,
    val publishedAt: Long? = null,
)

@Serializable
data class HistoryEntry(val video: YtVideo, val watchedAt: Long)

fun YtVideo.durationText(): String? {
    val total = durationSec?.takeIf { it > 0 } ?: return null
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

fun YtVideo.viewsText(): String? {
    val n = viewCount ?: return null
    return when {
        n >= 1_000_000_000 -> String.format(Locale.US, "%.1fB views", n / 1e9)
        n >= 1_000_000 -> String.format(Locale.US, "%.1fM views", n / 1e6)
        n >= 1_000 -> String.format(Locale.US, "%.1fK views", n / 1e3)
        else -> "$n views"
    }
}

fun YtVideo.subtitle(): String = listOfNotNull(channel.ifBlank { null }, viewsText()).joinToString(" \u00b7 ")

fun YtVideo.watchUrl(): String = "https://www.youtube.com/watch?v=$id"
