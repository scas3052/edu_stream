package org.edustream.adguard.trust

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the ad blocker treats as genuine: the app's own API server, servers that deliver the student's lessons,
 * and the playback resources of the lesson that is playing. Everything else is "third party" and is judged by
 * its own evidence.
 */
class TrustRegistry {

    /** The selected lesson's stream. [prefixes] are "host/dir/" strings covering its playlists and segments. */
    data class PlaybackScope(
        val videoId: String,
        val manifestUrl: String,
        val prefixes: List<String>,
        val expectedDurationMs: Long,
    )

    @Volatile
    var apiHost: String? = null
        private set

    private val contentHosts = ConcurrentHashMap<String, Int>()
    private val contentIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val scopes = CopyOnWriteArrayList<PlaybackScope>()

    /** Set by the playback safety net when a lesson must play without stream cleaning (fail-safe). */
    @Volatile
    var bypassVideoId: String? = null

    fun setApiBaseUrl(url: String?) {
        apiHost = url?.trim()?.toHttpUrlOrNull()?.host?.lowercase()
    }

    fun isApiHost(host: String): Boolean = apiHost?.equals(host, ignoreCase = true) == true

    fun isContentHost(host: String): Boolean = (contentHosts[host.lowercase()] ?: 0) >= 1

    fun isTrustedHost(host: String): Boolean {
        val h = host.lowercase()
        return isApiHost(h) || isContentHost(h) || scopes.any { s -> s.prefixes.any { it.startsWith("$h/") } }
    }

    fun registerContent(id: String?, hosts: Collection<String>) {
        if (!id.isNullOrBlank()) contentIds.add(id)
        for (h in hosts) contentHosts.merge(h.lowercase(), 1, Int::plus)
    }

    fun isKnownContentId(id: String): Boolean = id in contentIds

    fun hasCatalog(): Boolean = contentIds.isNotEmpty()

    fun beginPlayback(videoId: String, manifestUrl: String, expectedDurationMs: Long): PlaybackScope? {
        val url = manifestUrl.toHttpUrlOrNull() ?: return null
        scopes.firstOrNull { it.videoId == videoId && it.manifestUrl == manifestUrl }?.let { return it }
        val scope = PlaybackScope(videoId, manifestUrl, listOf(prefixOf(url)), expectedDurationMs)
        scopes.removeIf { it.videoId == videoId }
        scopes.add(scope)
        while (scopes.size > 8) scopes.removeAt(0)
        return scope
    }

    /** Variant / rendition playlists listed by a lesson's master playlist belong to the same lesson. */
    fun extendScope(masterUrl: HttpUrl, variant: HttpUrl) {
        val scope = scopeFor(masterUrl) ?: return
        val prefix = prefixOf(variant)
        if (scope.prefixes.any { prefix.startsWith(it) }) return
        val updated = scope.copy(prefixes = scope.prefixes + prefix)
        val i = scopes.indexOf(scope)
        if (i >= 0) scopes[i] = updated
    }

    fun scopeFor(url: HttpUrl): PlaybackScope? {
        val full = url.host.lowercase() + url.encodedPath
        return scopes.lastOrNull { s -> s.prefixes.any { full.startsWith(it) } }
    }

    fun scopeForVideo(videoId: String): PlaybackScope? = scopes.lastOrNull { it.videoId == videoId }

    fun reset() {
        contentHosts.clear()
        contentIds.clear()
        scopes.clear()
        bypassVideoId = null
    }

    companion object {
        fun dirPrefix(path: String): String {
            val i = path.lastIndexOf('/')
            return if (i >= 0) path.substring(0, i + 1) else "/"
        }

        fun prefixOf(url: HttpUrl): String = url.host.lowercase() + dirPrefix(url.encodedPath)
    }
}
