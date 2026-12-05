package org.edustream.adguard.learn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.edustream.adguard.rules.CompiledRules
import org.edustream.adguard.store.AdGuardStore
import org.edustream.adguard.trust.TrustRegistry

@Serializable
enum class LearnedKind { HOST, PATH, KEY }

@Serializable
data class LearnedEntry(
    val kind: LearnedKind,
    val value: String,
    val hits: Int = 1,
    val firstSeen: Long,
    val lastSeen: Long,
    val reason: String,
)

/**
 * "Seen once, blocked next time": ad sources identified with high confidence are remembered on the device.
 * Never learns the API server, lesson servers or the playing lesson's stream, and never learns protected or
 * lesson fields. Entries expire after a configurable number of days and can be cleared from the debug screen.
 */
class AdKnowledge(
    private val store: AdGuardStore,
    private val rules: () -> CompiledRules,
    private val trust: TrustRegistry,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val _entries = MutableStateFlow<List<LearnedEntry>>(emptyList())
    val entries: StateFlow<List<LearnedEntry>> = _entries.asStateFlow()

    @Volatile private var hosts: Set<String> = emptySet()
    @Volatile private var paths: List<String> = emptyList()
    @Volatile private var keys: Set<String> = emptySet()

    init {
        load()
    }

    fun isLearnedAdHost(host: String): Boolean {
        var h = host.lowercase()
        val set = hosts
        if (set.isEmpty()) return false
        while (true) {
            if (h in set) return true
            val i = h.indexOf('.')
            if (i < 0 || h.indexOf('.', i + 1) < 0) return false
            h = h.substring(i + 1)
        }
    }

    fun isLearnedAdPath(host: String, path: String): Boolean {
        val list = paths
        if (list.isEmpty()) return false
        val full = host.lowercase() + path
        return list.any { full.startsWith(it) }
    }

    fun isLearnedKey(normalizedKey: String): Boolean = normalizedKey in keys

    fun learnHost(host: String, reason: String): Boolean {
        val h = host.lowercase()
        if (h.isBlank() || trust.isTrustedHost(h)) return false
        return learn(LearnedKind.HOST, h, reason)
    }

    fun learnPath(host: String, dirPrefix: String, reason: String): Boolean =
        learn(LearnedKind.PATH, host.lowercase() + dirPrefix, reason)

    fun learnKey(normalizedKey: String, reason: String): Boolean {
        val r = rules()
        if (normalizedKey.length < 2 || normalizedKey in r.protectedKeys || normalizedKey in r.contentCore ||
            normalizedKey in r.contentContainers || normalizedKey in r.neverLearnKeys
        ) return false
        return learn(LearnedKind.KEY, normalizedKey, reason)
    }

    fun forget(entry: LearnedEntry) = synchronized(lock) {
        publish(_entries.value.filterNot { it.kind == entry.kind && it.value == entry.value })
    }

    fun clear() = synchronized(lock) { publish(emptyList()) }

    private fun learn(kind: LearnedKind, value: String, reason: String): Boolean {
        if (!rules().raw.learning.enabled) return false
        synchronized(lock) {
            val now = clock()
            val current = _entries.value
            val existing = current.firstOrNull { it.kind == kind && it.value == value }
            if (existing != null) {
                if (now - existing.lastSeen > HOUR) {
                    publish(current.map { if (it === existing) it.copy(hits = it.hits + 1, lastSeen = now) else it })
                }
                return false
            }
            val max = rules().raw.learning.maxEntries.coerceAtLeast(10)
            val updated = (current + LearnedEntry(kind, value, 1, now, now, reason))
                .sortedByDescending { it.lastSeen }
                .take(max)
            publish(updated)
            return true
        }
    }

    private fun publish(list: List<LearnedEntry>) {
        _entries.value = list
        hosts = list.filter { it.kind == LearnedKind.HOST }.map { it.value }.toSet()
        paths = list.filter { it.kind == LearnedKind.PATH }.map { it.value }
        keys = list.filter { it.kind == LearnedKind.KEY }.map { it.value }.toSet()
        try {
            store.putString(STORE_KEY, json.encodeToString(ListSerializer(LearnedEntry.serializer()), list))
        } catch (_: Exception) {
        }
    }

    private fun load() {
        val text = store.getString(STORE_KEY) ?: return
        val list = try {
            json.decodeFromString(ListSerializer(LearnedEntry.serializer()), text)
        } catch (_: Exception) {
            emptyList()
        }
        val expireMs = rules().raw.learning.expireDays.coerceAtLeast(1) * DAY
        val now = clock()
        synchronized(lock) { publish(list.filter { now - it.lastSeen < expireMs }) }
    }

    private companion object {
        const val STORE_KEY = "learned_sources"
        const val HOUR = 3_600_000L
        const val DAY = 86_400_000L
    }
}
