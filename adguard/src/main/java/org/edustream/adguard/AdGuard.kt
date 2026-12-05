package org.edustream.adguard

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.edustream.adguard.detect.Tokens
import org.edustream.adguard.detect.UrlScorer
import org.edustream.adguard.json.JsonAdSanitizer
import org.edustream.adguard.learn.AdKnowledge
import org.edustream.adguard.net.AdGuardInterceptor
import org.edustream.adguard.net.PurposeTagger
import org.edustream.adguard.net.RequestFilter
import org.edustream.adguard.net.RequestPurpose
import org.edustream.adguard.playback.PlaybackAdWatchdog
import org.edustream.adguard.rules.AdRulesParser
import org.edustream.adguard.rules.CompiledRules
import org.edustream.adguard.selftest.AdGuardSelfTest
import org.edustream.adguard.selftest.SelfTestResult
import org.edustream.adguard.stats.AdGuardStats
import org.edustream.adguard.stats.Layer
import org.edustream.adguard.store.AdGuardStore
import org.edustream.adguard.store.InMemoryAdGuardStore
import org.edustream.adguard.store.SharedPrefsAdGuardStore
import org.edustream.adguard.stream.DashAdSanitizer
import org.edustream.adguard.stream.HlsAdSanitizer
import org.edustream.adguard.trust.TrustRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Entry point of the ad blocker. Everything ad-related lives in this module; the app only:
 *   1. adds [interceptor] to its OkHttp clients (after the API-key interceptor),
 *   2. calls [attachToPlayer] for its ExoPlayer,
 *   3. shows [org.edustream.adguard.ui.AdGuardDebugScreen] somewhere in developer settings.
 * Remove those three lines (and the module) and the app works exactly as before, ads included.
 */
class AdGuard private constructor(
    private val store: AdGuardStore,
    private val builtInRules: () -> String,
) {
    data class RulesInfo(val version: Int, val source: String, val updated: String, val error: String? = null)

    val trust = TrustRegistry()
    val stats = AdGuardStats(store)

    @Volatile private var compiled: CompiledRules = loadRules()
    private val _rulesInfo = MutableStateFlow(infoFor(compiled, if (store.getString(KEY_RULES_OVERRIDE) != null) "downloaded" else "built-in"))
    val rulesInfo: StateFlow<RulesInfo> = _rulesInfo.asStateFlow()

    private val rulesProvider: () -> CompiledRules = { compiled }
    val knowledge = AdKnowledge(store, rulesProvider, trust)
    private val scorer = UrlScorer(rulesProvider, trust, knowledge)
    private val jsonSanitizer = JsonAdSanitizer(rulesProvider, scorer, knowledge).also { it.trustCheck = trust::isTrustedHost }
    private val hlsSanitizer = HlsAdSanitizer(rulesProvider, scorer, knowledge, trust)
    private val dashSanitizer = DashAdSanitizer(rulesProvider, scorer)
    internal val requestFilter = RequestFilter(rulesProvider, scorer, knowledge, trust)

    /** Application interceptor - see class docs. */
    val interceptor: Interceptor = AdGuardInterceptor(this)

    private val _enabled = MutableStateFlow(store.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val isEnabled: Boolean get() = _enabled.value

    private val declared = ConcurrentHashMap<String, CopyOnWriteArrayList<JsonAdSanitizer.DeclaredAdBreak>>()
    private val actedOn: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val json = Json { ignoreUnknownKeys = true }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        store.putBoolean(KEY_ENABLED, on)
        stats.event(Layer.SYSTEM, if (on) "Ad blocking turned ON" else "Ad blocking turned OFF - responses pass through untouched", "")
    }

    /** Tell the guard which server is the app's own API (its requests are never blocked, its host never learned). */
    fun setApiBaseUrl(url: String?) = trust.setApiBaseUrl(url)

    /** Layer 4: attaches the playback safety net to the app's player. Call [PlaybackAdWatchdog.detach] on release. */
    fun attachToPlayer(player: ExoPlayer): PlaybackAdWatchdog = PlaybackAdWatchdog(this, player).also { it.attach() }

    /** Ad breaks the API declared for a lesson (their data was removed, but the timing is kept for the safety net). */
    fun declaredBreaksFor(videoId: String): List<JsonAdSanitizer.DeclaredAdBreak> = declared[videoId]?.toList().orEmpty()

    /** True when a cleaning layer changed something for this lesson (used by the fail-safe). */
    fun hasActedOn(videoId: String): Boolean = videoId in actedOn

    fun resetCounters() = stats.reset()

    /** Runs the built-in scenario suite in an isolated sandbox (does not touch counters or learned sources). */
    fun runSelfTest(): List<SelfTestResult> = AdGuardSelfTest(builtInRules()).run()

    // ------------------------------------------------------------------ rules management

    /** Downloads, validates and applies a newer rules file without an app update. Throws with a readable message. */
    fun updateRulesFrom(url: String, client: OkHttpClient = OkHttpClient()): RulesInfo {
        val tagged = client.newBuilder().apply { interceptors().add(0, PurposeTagger(RequestPurpose.RULES_UPDATE)) }.build()
        val text = tagged.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            require(resp.isSuccessful) { "Server answered ${resp.code}" }
            resp.body?.string().orEmpty()
        }
        val parsed = AdRulesParser.parse(text)
        compiled = parsed
        store.putString(KEY_RULES_OVERRIDE, text)
        val info = infoFor(parsed, "downloaded")
        _rulesInfo.value = info
        stats.event(Layer.SYSTEM, "Detection rules updated to version ${parsed.raw.version}", url)
        return info
    }

    fun resetRules() {
        store.putString(KEY_RULES_OVERRIDE, null)
        compiled = AdRulesParser.parse(builtInRules())
        _rulesInfo.value = infoFor(compiled, "built-in")
        stats.event(Layer.SYSTEM, "Detection rules reset to the built-in version ${compiled.raw.version}", "")
    }

    private fun loadRules(): CompiledRules {
        store.getString(KEY_RULES_OVERRIDE)?.let { text ->
            try {
                return AdRulesParser.parse(text)
            } catch (_: Exception) {
                store.putString(KEY_RULES_OVERRIDE, null)
            }
        }
        return AdRulesParser.parse(builtInRules())
    }

    private fun infoFor(r: CompiledRules, source: String) = RulesInfo(r.raw.version, source, r.raw.updated)

    // ------------------------------------------------------------------ used by the interceptor

    internal fun <T> safely(what: String, fallback: T, block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        stats.update { it.copy(errorsPassedThrough = it.errorsPassedThrough + 1) }
        stats.event(Layer.SYSTEM, "Error during $what - passed through untouched", t.javaClass.simpleName, listOfNotNull(t.message))
        fallback
    }

    internal fun onRequestBlocked(request: Request, purpose: RequestPurpose, decision: RequestFilter.Decision.Block) {
        stats.update { it.copy(requestsBlocked = it.requestsBlocked + 1) }
        stats.event(Layer.REQUEST, "Stopped ${decision.kind.label()} request (${purpose.name.lowercase()})", request.url.toString(), decision.reasons, decision.score)
        if (purpose == RequestPurpose.PLAYER || purpose == RequestPurpose.PLAYER_PREVIEW) {
            trust.scopeFor(request.url)?.let { actedOn += it.videoId }
        }
    }

    private fun RequestFilter.BlockKind.label() = when (this) {
        RequestFilter.BlockKind.AD_MARKUP -> "ad (VAST/VMAP)"
        RequestFilter.BlockKind.TRACKER -> "ad / tracking"
        RequestFilter.BlockKind.AD_MEDIA -> "ad media"
    }

    /** Returns the cleaned body, or null when the response should pass through unchanged. */
    internal fun cleanBody(kind: AdGuardInterceptor.BodyKind, bytes: ByteArray, request: Request, purpose: RequestPurpose): ByteArray? {
        val countStats = purpose != RequestPurpose.PLAYER_PREVIEW
        return when (kind) {
            AdGuardInterceptor.BodyKind.JSON -> cleanJson(bytes, request, countStats)
            AdGuardInterceptor.BodyKind.HLS -> cleanHls(bytes, request, countStats)
            AdGuardInterceptor.BodyKind.DASH -> cleanDash(bytes, request, countStats)
            AdGuardInterceptor.BodyKind.XML -> neutralizeAdMarkup(bytes, request, countStats)
            else -> null
        }
    }

    private fun cleanJson(bytes: ByteArray, request: Request, countStats: Boolean): ByteArray? {
        val root: JsonElement = try {
            json.parseToJsonElement(bytes.decodeToString())
        } catch (_: Exception) {
            return null // not JSON after all - pass through
        }
        val result = jsonSanitizer.sanitize(root)
        for (item in result.contentItems) trust.registerContent(item.id, item.hosts)
        for (b in result.declaredBreaks) {
            val list = declared.getOrPut(b.contentId) { CopyOnWriteArrayList() }
            if (list.none { it.startSec == b.startSec && it.durationSec == b.durationSec }) list += b
        }
        learnFrom(result)
        if (countStats) stats.update { it.copy(responsesInspected = it.responsesInspected + 1) }
        if (!result.changed) {
            if (countStats) {
                stats.update { it.copy(responsesUnchanged = it.responsesUnchanged + 1) }
                stats.event(Layer.RESPONSE, "Response passed through unchanged (no ads found)", request.url.toString())
            }
            return null
        }
        if (countStats) {
            stats.update { it.copy(responsesCleaned = it.responsesCleaned + 1, adItemsRemoved = it.adItemsRemoved + result.removals.size) }
            for (rem in result.removals) {
                stats.event(Layer.RESPONSE, "Removed ${rem.path}", request.url.encodedPath, rem.reasons + "content: ${rem.preview}", rem.score)
            }
        }
        return result.output.toString().toByteArray(Charsets.UTF_8)
    }

    private fun learnFrom(result: JsonAdSanitizer.Result) {
        val r = compiled
        for (rem in result.removals) {
            for (u in rem.urls) {
                val url = scorer.parse(u) ?: continue
                val own = scorer.score(url, considerOrigin = false).score
                val media = MEDIA_EXT.containsMatchIn(url.encodedPath)
                if (own >= 1.0 || (media && rem.score >= r.t.learn)) knowledge.learnHost(url.host, "found in removed ad data (${rem.path})")
            }
            val key = rem.key
            if (key != null && rem.score >= r.t.learn &&
                (rem.kind == JsonAdSanitizer.Removal.Kind.FIELD || rem.kind == JsonAdSanitizer.Removal.Kind.CONTAINER) &&
                jsonSanitizer.keyScore(key) < 0.5
            ) {
                knowledge.learnKey(Tokens.normalizeKey(key), "ad container at ${rem.path}")
            }
        }
    }

    private fun cleanHls(bytes: ByteArray, request: Request, countStats: Boolean): ByteArray? {
        val scope = trust.scopeFor(request.url)
        if (scope != null && trust.bypassVideoId == scope.videoId) return null
        val result = hlsSanitizer.sanitize(bytes.decodeToString(), request.url, scope)
        if (countStats && !result.isMaster) {
            for (n in result.notes) if (n.startsWith("not confident")) stats.event(Layer.STREAM, "Left a playlist untouched", request.url.toString(), listOf(n))
        }
        if (!result.changed) return null
        scope?.let { actedOn += it.videoId }
        if (countStats) {
            stats.update {
                it.copy(
                    playlistsCleaned = it.playlistsCleaned + 1,
                    streamSegmentsRemoved = it.streamSegmentsRemoved + result.removedSegments,
                    streamAdSecondsRemoved = it.streamAdSecondsRemoved + result.removedSeconds,
                    streamMarkersRemoved = it.streamMarkersRemoved + result.markersRemoved,
                )
            }
            for (range in result.ranges) {
                stats.event(
                    Layer.STREAM,
                    "Removed ad segments %.0fs-%.0fs (%d segments)".format(range.startSec, range.endSec, range.segments),
                    request.url.toString(), range.reasons + result.notes, range.score,
                )
            }
            if (result.ranges.isEmpty()) stats.event(Layer.STREAM, "Removed ${result.markersRemoved} ad marker(s)", request.url.toString(), result.notes)
            for (l in result.learned) stats.event(Layer.STREAM, "Learned ad source", l)
        }
        return result.text?.toByteArray(Charsets.UTF_8)
    }

    private fun cleanDash(bytes: ByteArray, request: Request, countStats: Boolean): ByteArray? {
        val scope = trust.scopeFor(request.url)
        if (scope != null && trust.bypassVideoId == scope.videoId) return null
        val result = dashSanitizer.sanitize(bytes.decodeToString(), request.url, scope)
        if (!result.changed) return null
        scope?.let { actedOn += it.videoId }
        if (countStats) {
            stats.update {
                it.copy(
                    playlistsCleaned = it.playlistsCleaned + 1,
                    streamSegmentsRemoved = it.streamSegmentsRemoved + result.removedPeriods,
                    streamAdSecondsRemoved = it.streamAdSecondsRemoved + result.removedSeconds,
                )
            }
            stats.event(Layer.STREAM, "Removed ${result.removedPeriods} ad period(s) from a DASH manifest", request.url.toString(), result.reasons + result.notes)
        }
        return result.text?.toByteArray(Charsets.UTF_8)
    }

    private fun neutralizeAdMarkup(bytes: ByteArray, request: Request, countStats: Boolean): ByteArray? {
        val head = bytes.decodeToString().take(4096)
        val isVast = VAST_ROOT.containsMatchIn(head)
        val isVmap = VMAP_ROOT.containsMatchIn(head)
        if (!isVast && !isVmap) return null
        if (isVast && !head.contains("<Ad", ignoreCase = false)) return null
        if (countStats) {
            stats.update { it.copy(vastNeutralized = it.vastNeutralized + 1) }
            stats.event(Layer.RESPONSE, "Replaced an ad document with an empty one", request.url.toString(), listOf(if (isVmap) "VMAP ad schedule" else "VAST ad"))
        }
        return (if (isVmap) EMPTY_VMAP else AdGuardInterceptor.EMPTY_VAST).toByteArray(Charsets.UTF_8)
    }

    internal fun onFailSafe(videoId: String, details: String) {
        trust.bypassVideoId = videoId
        stats.update { it.copy(failSafeActivations = it.failSafeActivations + 1) }
        stats.event(Layer.PLAYBACK, "Fail-safe: reloading this lesson without stream cleaning", videoId, listOf(details))
    }

    internal fun recordSkip(videoId: String, fromMs: Long, toMs: Long, why: String) {
        stats.update { it.copy(playbackSkips = it.playbackSkips + 1, playbackSecondsSkipped = it.playbackSecondsSkipped + (toMs - fromMs) / 1000.0) }
        stats.event(Layer.PLAYBACK, "Skipped ad %.1fs-%.1fs".format(fromMs / 1000.0, toMs / 1000.0), videoId, listOf(why))
    }

    internal fun note(layer: Layer, title: String, target: String, details: List<String> = emptyList()) = stats.event(layer, title, target, details)

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_RULES_OVERRIDE = "rules_override"
        private const val RULES_ASSET = "adguard/rules.json"
        private val MEDIA_EXT = Regex("\\.(mp4|m3u8|ts|webm|mpd)$")
        private val VAST_ROOT = Regex("<\\s*VAST[\\s>/]")
        private val VMAP_ROOT = Regex("<\\s*(vmap:)?VMAP[\\s>]")
        const val EMPTY_VMAP = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><vmap:VMAP xmlns:vmap=\"http://www.iab.net/videosuite/vmap\" version=\"1.0\"/>"

        /** Production instance: settings in SharedPreferences, rules from assets/adguard/rules.json. */
        fun create(context: Context): AdGuard {
            val app = context.applicationContext
            return AdGuard(SharedPrefsAdGuardStore(app)) { app.assets.open(RULES_ASSET).bufferedReader().use { it.readText() } }
        }

        /** Isolated instance for tests and the self-test. */
        fun createForTesting(rulesJson: String, store: AdGuardStore = InMemoryAdGuardStore()): AdGuard =
            AdGuard(store) { rulesJson }
    }
}
