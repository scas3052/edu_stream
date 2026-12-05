package org.edustream.adguard.stats

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.edustream.adguard.store.AdGuardStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class Layer(val label: String) {
    RESPONSE("Response cleaning"),
    REQUEST("Request blocking"),
    STREAM("Stream cleaning"),
    PLAYBACK("Playback safety net"),
    SYSTEM("System"),
}

@Serializable
data class AdGuardCounters(
    val responsesInspected: Long = 0,
    val responsesCleaned: Long = 0,
    val responsesUnchanged: Long = 0,
    val adItemsRemoved: Long = 0,
    val requestsBlocked: Long = 0,
    val vastNeutralized: Long = 0,
    val playlistsCleaned: Long = 0,
    val streamSegmentsRemoved: Long = 0,
    val streamAdSecondsRemoved: Double = 0.0,
    val streamMarkersRemoved: Long = 0,
    val playbackSkips: Long = 0,
    val playbackSecondsSkipped: Double = 0.0,
    val failSafeActivations: Long = 0,
    val errorsPassedThrough: Long = 0,
    val sinceMs: Long = 0,
)

data class AdGuardEvent(
    val id: Long,
    val timeMs: Long,
    val layer: Layer,
    val title: String,
    val target: String,
    val details: List<String>,
    val score: Double? = null,
)

/** Counters (kept across restarts) and a short in-memory log of what the ad blocker did, for the debug screen. */
class AdGuardStats(private val store: AdGuardStore, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _counters = MutableStateFlow(load())
    val counters: StateFlow<AdGuardCounters> = _counters.asStateFlow()
    private val _events = MutableStateFlow<List<AdGuardEvent>>(emptyList())
    val events: StateFlow<List<AdGuardEvent>> = _events.asStateFlow()
    private val ids = AtomicLong(1)
    private val persistScheduled = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "adguard-stats").apply { isDaemon = true } }

    fun update(block: (AdGuardCounters) -> AdGuardCounters) {
        _counters.update(block)
        schedulePersist()
    }

    fun event(layer: Layer, title: String, target: String, details: List<String> = emptyList(), score: Double? = null) {
        val e = AdGuardEvent(ids.getAndIncrement(), clock(), layer, title, target.take(300), details.take(8), score)
        _events.update { (listOf(e) + it).take(MAX_EVENTS) }
    }

    fun reset() {
        _counters.value = AdGuardCounters(sinceMs = clock())
        _events.value = emptyList()
        schedulePersist()
    }

    private fun load(): AdGuardCounters {
        val text = store.getString(KEY) ?: return AdGuardCounters(sinceMs = clock())
        return try {
            json.decodeFromString(AdGuardCounters.serializer(), text)
        } catch (_: Exception) {
            AdGuardCounters(sinceMs = clock())
        }
    }

    private fun schedulePersist() {
        if (!persistScheduled.compareAndSet(false, true)) return
        executor.schedule({
            persistScheduled.set(false)
            try {
                store.putString(KEY, json.encodeToString(AdGuardCounters.serializer(), _counters.value))
            } catch (_: Exception) {
            }
        }, 1500, TimeUnit.MILLISECONDS)
    }

    private companion object {
        const val KEY = "counters"
        const val MAX_EVENTS = 300
    }
}
