package org.edustream.app.data.youtube

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** What the user has watched in the YouTube tab. Kept only on this device; it feeds the recommendations. */
class WatchHistory(context: Context) {
    private val prefs = context.getSharedPreferences("youtube_history", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(HistoryEntry.serializer())

    private val _entries = MutableStateFlow(read())

    /** Newest first. */
    val entries: StateFlow<List<HistoryEntry>> = _entries

    fun record(video: YtVideo) {
        val rest = _entries.value.filter { it.video.id != video.id }
        update((listOf(HistoryEntry(video, System.currentTimeMillis())) + rest).take(MAX_ENTRIES))
    }

    fun remove(id: String) = update(_entries.value.filter { it.video.id != id })

    fun clear() = update(emptyList())

    private fun update(list: List<HistoryEntry>) {
        _entries.value = list
        prefs.edit().putString(KEY, json.encodeToString(serializer, list)).apply()
    }

    private fun read(): List<HistoryEntry> = try {
        json.decodeFromString(serializer, prefs.getString(KEY, null) ?: "[]")
    } catch (_: Exception) {
        emptyList()
    }

    private companion object {
        const val KEY = "entries"
        const val MAX_ENTRIES = 150
    }
}
