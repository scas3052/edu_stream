package org.edustream.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Remembers where the student stopped in each lesson ("resume from where you left off" + progress bars). */
class ResumeStore(context: Context) {
    data class Entry(val positionMs: Long, val durationMs: Long, val updatedAt: Long) {
        val completed: Boolean get() = durationMs > 0 && positionMs >= durationMs - 5_000
        val fraction: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    }

    private val prefs = context.getSharedPreferences("resume_positions", Context.MODE_PRIVATE)
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<Map<String, Entry>> = _entries.asStateFlow()

    fun get(id: String): Entry? = _entries.value[id]

    /** Start position for a lesson: where the student left off, or 0 if new / finished. */
    fun resumePositionFor(id: String): Long = get(id)?.takeIf { !it.completed && it.positionMs > 5_000 }?.positionMs ?: 0L

    fun save(id: String, positionMs: Long, durationMs: Long) {
        if (id.isBlank() || durationMs <= 0 || positionMs < 0) return
        val entry = Entry(positionMs.coerceAtMost(durationMs), durationMs, System.currentTimeMillis())
        _entries.update { it + (id to entry) }
        prefs.edit().putString(id, "${entry.positionMs}|${entry.durationMs}|${entry.updatedAt}").apply()
    }

    private fun load(): Map<String, Entry> = prefs.all.mapNotNull { (k, v) ->
        val parts = (v as? String)?.split('|') ?: return@mapNotNull null
        if (parts.size != 3) return@mapNotNull null
        val e = Entry(parts[0].toLongOrNull() ?: return@mapNotNull null, parts[1].toLongOrNull() ?: 0, parts[2].toLongOrNull() ?: 0)
        k to e
    }.toMap()
}
