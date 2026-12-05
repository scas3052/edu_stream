package org.edustream.adguard.selftest

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.edustream.adguard.AdGuard
import org.edustream.adguard.net.RequestPurpose
import org.edustream.adguard.stream.Scte35
import org.edustream.adguard.selftest.SelfTestFixtures as F
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class SelfTestResult(val layer: String, val name: String, val passed: Boolean, val details: List<String> = emptyList())

/**
 * Simulates the backend sending ads in every form - inside API responses, as outgoing ad/tracking requests and
 * inside video streams - and checks that each is removed while lessons, access control and ad-free responses are
 * left exactly as they were. Runs against an isolated AdGuard instance and a fake network (no real requests).
 */
class AdGuardSelfTest(private val rulesJson: String) {

    private class Served(val code: Int, val type: String, val body: String)

    private class FakeNetwork : Interceptor {
        val seen = CopyOnWriteArrayList<Request>()
        private val routes = ConcurrentHashMap<String, Served>()
        fun serve(url: String, body: String, type: String = "application/json", code: Int = 200) {
            routes[url] = Served(code, type, body)
        }
        fun reached(url: String) = seen.any { it.url.toString() == url }
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            seen += req
            val s = routes[req.url.toString()] ?: Served(200, "image/gif", "GIF89a")
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(s.code).message("fake")
                .body(s.body.toResponseBody(s.type.toMediaTypeOrNull())).build()
        }
    }

    private class Env(rulesJson: String, enabled: Boolean = true) {
        val guard = AdGuard.createForTesting(rulesJson).also {
            it.setApiBaseUrl(F.API_BASE)
            if (!enabled) it.setEnabled(false)
        }
        val net = FakeNetwork()
        private val keyInterceptor = Interceptor { chain ->
            val r = chain.request()
            if (r.url.host == "api.school.example") chain.proceed(r.newBuilder().header("X-API-Key", F.API_KEY).build()) else chain.proceed(r)
        }
        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(keyInterceptor).addInterceptor(guard.interceptor).addInterceptor(net).build()

        fun get(url: String, purpose: RequestPurpose): Triple<Int, String, String?> {
            val req = Request.Builder().url(url).tag(RequestPurpose::class.java, purpose).build()
            client.newCall(req).execute().use { r -> return Triple(r.code, r.body?.string().orEmpty(), r.header("X-AdGuard")) }
        }
    }

    fun run(): List<SelfTestResult> {
        val out = ArrayList<SelfTestResult>()
        fun check(layer: String, name: String, block: () -> Pair<Boolean, List<String>>) {
            out += try {
                val (ok, details) = block()
                SelfTestResult(layer, name, ok, details)
            } catch (t: Throwable) {
                SelfTestResult(layer, name, false, listOf("crashed: ${t.javaClass.simpleName}: ${t.message}"))
            }
        }
        val json = Json { ignoreUnknownKeys = true }
        val env = Env(rulesJson)
        val listUrl = F.API_BASE + "videos"
        env.net.serve(listUrl, F.JSON_WITH_ADS)

        // ---------------- layer 1
        check(L1, "Ad data inside an API response is removed") {
            val (_, body, marker) = env.get(listUrl, RequestPurpose.API)
            val ids = idsIn(json.parseToJsonElement(body))
            val leftovers = F.AD_HOST_WORDS.filter { it in body }
            val ok = F.LESSON_IDS.all { it in ids } && F.AD_IDS.none { it in ids } && leftovers.isEmpty() && marker == "cleaned"
            ok to listOf("lessons kept: ${F.LESSON_IDS.filter { it in ids }}", "sponsored items left: ${F.AD_IDS.filter { it in ids }}", "ad servers still mentioned: $leftovers")
        }
        check(L1, "Cleaning only deletes - nothing is added or changed") {
            val (_, body, _) = env.get(listUrl, RequestPurpose.API)
            val ok = isSubset(json.parseToJsonElement(body), json.parseToJsonElement(F.JSON_WITH_ADS))
            ok to listOf("cleaned response is a strict subset of the original: $ok")
        }
        check(L1, "A lesson about advertising is not mistaken for an ad") {
            val (_, body, _) = env.get(listUrl, RequestPurpose.API)
            val ok = "How Advertising Works" in body && "\"chapters\"" in body && "creativeCommons" in body
            ok to listOf("'How Advertising Works', its chapters and its licence kept: $ok")
        }
        check(L1, "Ad-free response passes through byte-for-byte") {
            val url = F.API_BASE + "clean"
            env.net.serve(url, F.JSON_CLEAN)
            val (_, body, marker) = env.get(url, RequestPurpose.API)
            (body == F.JSON_CLEAN && marker == null) to listOf("identical: ${body == F.JSON_CLEAN}")
        }
        check(L1, "Access control untouched: 401 response and API key unchanged") {
            val url = F.API_BASE + "denied"
            env.net.serve(url, F.JSON_ERROR_401, code = 401)
            val (code, body, _) = env.get(url, RequestPurpose.API)
            val sentKey = env.net.seen.lastOrNull { it.url.toString() == url }?.header("X-API-Key")
            (code == 401 && body == F.JSON_ERROR_401 && sentKey == F.API_KEY) to listOf("status $code, body identical ${body == F.JSON_ERROR_401}, key sent unchanged ${sentKey == F.API_KEY}")
        }
        check(L1, "Malformed response passes through untouched") {
            val url = F.API_BASE + "broken"
            val broken = "{\"items\": [ {\"id\": \"x\", \"ads\": "
            env.net.serve(url, broken)
            val (_, body, _) = env.get(url, RequestPurpose.API)
            (body == broken) to listOf("identical: ${body == broken}")
        }
        check(L1, "Ad timing is kept for the playback safety net") {
            val breaks = env.guard.declaredBreaksFor("lesson-3")
            breaks.any { it.startSec == 12.0 && it.durationSec == 5.0 } to listOf("declared breaks for lesson-3: ${breaks.map { "${it.startSec}s+${it.durationSec}s" }}")
        }

        // ---------------- layer 2
        val vast = "https://ads.adserve-example.net/vast?iu=/1/edu&correlator=[TIMESTAMP]"
        check(L2, "Ad (VAST) request answered with 'no ads' and never sent") {
            val (code, body, _) = env.get(vast, RequestPurpose.OTHER)
            val ok = code == 200 && "<VAST" in body && "<Ad" !in body && !env.net.reached(vast)
            ok to listOf("reached the network: ${env.net.reached(vast)}")
        }
        for ((name, url, purpose) in listOf(
            Triple("Tracking pixel stopped", "https://px.trk-example.net/p.gif?e=imp&cb=[CACHEBUSTER]", RequestPurpose.IMAGE),
            Triple("Analytics beacon stopped", "https://beacon.metrics-example.io/collect?ev=view&utm_source=app", RequestPurpose.OTHER),
            Triple("Click tracker stopped", "https://clk.adserve-example.net/click?adid=77&cb=123", RequestPurpose.OTHER),
        )) {
            check(L2, name) {
                val (code, _, marker) = env.get(url, purpose)
                (code == 204 && marker == "blocked" && !env.net.reached(url)) to listOf("status $code, reached the network: ${env.net.reached(url)}")
            }
        }
        for ((name, url, purpose) in listOf(
            Triple("Lesson thumbnail allowed", "https://media.school.example/thumbs/lesson-1.jpg", RequestPurpose.IMAGE),
            Triple("Thumbnail of the advertising lesson allowed", "https://media.school.example/thumbs/how-ads-work.jpg", RequestPurpose.IMAGE),
            Triple("API call allowed even with ad words in its path", F.API_BASE + "ads-and-media/videos", RequestPurpose.API),
        )) {
            check(L2, name) {
                env.get(url, purpose)
                env.net.reached(url) to listOf("reached the network: ${env.net.reached(url)}")
            }
        }
        check(L2, "Learning: a tracker seen once is blocked next time, even on a harmless path") {
            val url = "https://px.trk-example.net/static/logo.png"
            val (code, _, _) = env.get(url, RequestPurpose.IMAGE)
            (code == 204 && !env.net.reached(url)) to listOf("learned: ${env.guard.knowledge.isLearnedAdHost("px.trk-example.net")}")
        }

        // ---------------- layer 3
        fun hls(name: String, playlist: String, lesson: String, expectedSec: Int, verify: (String, String?) -> Pair<Boolean, List<String>>) {
            check(L3, name) {
                val master = "https://media.school.example/hls/$lesson/master.m3u8"
                env.guard.trust.beginPlayback(lesson, master, expectedSec * 1000L)
                val url = "https://media.school.example/hls/$lesson/360p/index.m3u8"
                env.net.serve(url, playlist, "application/vnd.apple.mpegurl")
                val (_, body, marker) = env.get(url, RequestPurpose.PLAYER)
                verify(body, marker)
            }
        }
        val lessonSegs = (0..5).map { "seg_%03d.ts".format(it) }
        fun uris(p: String) = p.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        fun seconds(p: String) = p.lines().filter { it.startsWith("#EXTINF:") }.sumOf { it.substring(8).substringBefore(',').toDouble() }
        hls("SCTE-35 cue-marked pre-roll removed", F.HLS_CUE, "l-cue", 24) { body, _ ->
            val ok = uris(body) == lessonSegs && seconds(body) == 24.0 && "CUE-OUT" !in body
            ok to listOf("segments: ${uris(body).size}, length ${seconds(body)}s")
        }
        hls("DATERANGE (SCTE35-OUT) mid-roll removed", F.HLS_DATERANGE, "l-daterange", 24) { body, _ ->
            val ok = uris(body) == lessonSegs && "DATERANGE" !in body
            ok to listOf("segments: ${uris(body)}")
        }
        hls("Unmarked mid-roll from another server removed (structure)", F.HLS_UNMARKED, "l-unmarked", 24) { body, _ ->
            val ok = uris(body) == lessonSegs && seconds(body) == 24.0
            ok to listOf("segments: ${uris(body).size}, length ${seconds(body)}s")
        }
        hls("Interstitial ad removed, lesson untouched", F.HLS_INTERSTITIAL, "l-interstitial", 24) { body, _ ->
            val ok = uris(body) == lessonSegs && "interstitial" !in body
            ok to listOf("segments kept: ${uris(body).size}")
        }
        hls("Lesson with a legitimate discontinuity passes untouched", F.HLS_LEGIT_DISCONTINUITY, "l-legit", 24) { body, marker ->
            (body == F.HLS_LEGIT_DISCONTINUITY && marker == null) to listOf("identical: ${body == F.HLS_LEGIT_DISCONTINUITY}")
        }
        hls("Ad-free playlist passes byte-for-byte", F.HLS_CLEAN, "l-clean", 24) { body, marker ->
            (body == F.HLS_CLEAN && marker == null) to listOf("identical: ${body == F.HLS_CLEAN}")
        }
        hls("Never cuts into a lesson when unsure", F.HLS_PROTECT, "l-protect", 24) { body, _ ->
            (body == F.HLS_PROTECT) to listOf("left untouched: ${body == F.HLS_PROTECT}")
        }
        check(L3, "DASH ad period removed and timeline re-timed") {
            val url = "https://media.school.example/dash/lesson-1/manifest.mpd"
            env.guard.trust.beginPlayback("dash-lesson", url, 40_000)
            env.net.serve(url, F.DASH_WITH_AD_PERIOD, "application/dash+xml")
            val (_, body, _) = env.get(url, RequestPurpose.PLAYER)
            val ok = "ad-break-1" !in body && "content-1" in body && "content-2" in body && "PT40.000S" in body && "start=\"PT20.000S\"" in body
            ok to listOf("ad period removed: ${"ad-break-1" !in body}, duration now 40s: ${"PT40.000S" in body}")
        }
        check(L3, "SCTE-35 ad signals decoded (hex and base64)") {
            val a = Scte35.fromText(F.SCTE35_OUT_HEX)
            val b = Scte35.fromText(F.SCTE35_OUT_B64)
            val ok = a?.isAdStart == true && b?.isAdStart == true && a?.durationSec == 8.0 && b?.durationSec == 8.0
            ok to listOf("hex: ${a?.durationSec}s, base64: ${b?.durationSec}s")
        }

        // ---------------- off switch
        check(SYS, "Switched off: everything passes through untouched") {
            val off = Env(rulesJson, enabled = false)
            off.net.serve(listUrl, F.JSON_WITH_ADS)
            val (_, body, _) = off.get(listUrl, RequestPurpose.API)
            off.get(vast, RequestPurpose.OTHER)
            (body == F.JSON_WITH_ADS && off.net.reached(vast)) to listOf("response identical: ${body == F.JSON_WITH_ADS}")
        }
        return out
    }

    private fun idsIn(e: JsonElement, out: MutableSet<String> = HashSet()): Set<String> {
        when (e) {
            is JsonObject -> {
                (e["id"] as? JsonPrimitive)?.let { if (it.isString) out += it.content }
                e.values.forEach { idsIn(it, out) }
            }
            is JsonArray -> e.forEach { idsIn(it, out) }
            else -> Unit
        }
        return out
    }

    /** Every member / element of [a] exists, identical, in [b] (in order for arrays). */
    private fun isSubset(a: JsonElement, b: JsonElement): Boolean = when (a) {
        is JsonObject -> b is JsonObject && a.all { (k, v) -> b[k]?.let { isSubset(v, it) } == true }
        is JsonArray -> {
            if (b !is JsonArray) false else {
                var j = 0
                var ok = true
                for (x in a) {
                    while (j < b.size && !isSubset(x, b[j])) j++
                    if (j == b.size) {
                        ok = false
                        break
                    }
                    j++
                }
                ok
            }
        }
        is JsonPrimitive -> a == b
    }

    private companion object {
        const val L1 = "1 - API responses"
        const val L2 = "2 - Outgoing requests"
        const val L3 = "3 - Video streams"
        const val SYS = "Off switch"
    }
}
