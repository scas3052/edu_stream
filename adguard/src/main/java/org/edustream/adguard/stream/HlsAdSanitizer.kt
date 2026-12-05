package org.edustream.adguard.stream

import okhttp3.HttpUrl
import org.edustream.adguard.detect.Evidence
import org.edustream.adguard.detect.Tokens
import org.edustream.adguard.detect.UrlScorer
import org.edustream.adguard.learn.AdKnowledge
import org.edustream.adguard.rules.CompiledRules
import org.edustream.adguard.trust.TrustRegistry
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * Layer 3 - removes ad segments from HLS playlists before the player reads them.
 *
 * Signals, strongest first: SCTE-35 cue tags (#EXT-X-CUE-OUT/-CONT/-IN, #EXT-OATCLS-SCTE35,
 * #EXT-X-SPLICEPOINT-SCTE35, #EXT-X-SCTE35), #EXT-X-DATERANGE ad breaks (SCTE35-OUT / ad classes), HLS
 * interstitials, learned ad sources, and structure: a short run between discontinuities that comes from another
 * server/folder with different segment naming and ad-ish words. Removal keeps playback seamless (discontinuities,
 * encryption keys and init segments are carried over; live sequence numbers are remapped) and is abandoned
 * whenever it would cut into the lesson (checked against the lesson length the API reported).
 */
class HlsAdSanitizer(
    private val rulesProvider: () -> CompiledRules,
    private val scorer: UrlScorer,
    private val knowledge: AdKnowledge,
    private val trust: TrustRegistry,
) {
    data class RemovedRange(val startSec: Double, val endSec: Double, val segments: Int, val score: Double, val reasons: List<String>)

    class Result(
        val text: String?,
        val isMaster: Boolean,
        val removedSegments: Int,
        val removedSeconds: Double,
        val markersRemoved: Int,
        val ranges: List<RemovedRange>,
        val notes: List<String>,
        val learned: List<String>,
    ) {
        val changed: Boolean get() = text != null
    }

    private class Line(val index: Int, val raw: String) {
        val t: String = raw.trim()
    }

    private class Segment(
        val i: Int,
        val pre: List<Line>,
        val uriLine: Line,
        val uri: HttpUrl?,
        val duration: Double,
        val discontinuities: Int,
        var pdtMs: Double?,
        val keyLines: List<String>,
        val mapLine: String?,
    ) {
        var start = 0.0
        var score = 0.0
        var explicit = false
        val reasons = ArrayList<String>()
    }

    private val liveState = ConcurrentHashMap<String, MutableSet<Long>>()

    fun sanitize(text: String, url: HttpUrl, scope: TrustRegistry.PlaybackScope?): Result {
        val notes = ArrayList<String>()
        val lines = text.split('\n').mapIndexed { i, s -> Line(i, s) }
        if (lines.isEmpty() || !lines[0].t.startsWith("#EXTM3U")) return unchanged(notes)
        if (lines.any { it.t.startsWith("#EXT-X-STREAM-INF") }) return sanitizeMaster(lines, url)
        if (lines.any { it.t.startsWith("#EXT-X-PART:") || it.t.startsWith("#EXT-X-SKIP") || it.t.startsWith("#EXT-X-PRELOAD-HINT") }) {
            notes += "low-latency playlist: left for the playback safety net"
            return unchanged(notes)
        }
        val r = rulesProvider()
        val h = r.hls

        // ---------------- parse
        val header = ArrayList<Line>()
        val segs = ArrayList<Segment>()
        var pending = ArrayList<Line>()
        var firstSegmentSeen = false
        var keyState = LinkedHashMap<String, String>()
        var mapState: String? = null
        var mediaSequence = 0L
        var vod = false
        for (line in lines) {
            val t = line.t
            if (t.isEmpty()) {
                pending.add(line)
                continue
            }
            if (t.startsWith("#")) {
                if (!firstSegmentSeen && HEADER_TAGS.any { t.startsWith(it) }) {
                    header += line
                    if (t.startsWith("#EXT-X-MEDIA-SEQUENCE:")) mediaSequence = t.substringAfter(':').trim().toLongOrNull() ?: 0L
                    if (t.startsWith("#EXT-X-PLAYLIST-TYPE:VOD")) vod = true
                    continue
                }
                firstSegmentSeen = true
                pending.add(line)
                if (t.startsWith("#EXT-X-KEY")) {
                    val a = attrs(t)
                    keyState = if ((a["METHOD"] ?: "NONE") == "NONE") LinkedHashMap() else LinkedHashMap(keyState).also { it[a["KEYFORMAT"] ?: "identity"] = line.raw }
                } else if (t.startsWith("#EXT-X-MAP")) {
                    mapState = line.raw
                }
                continue
            }
            firstSegmentSeen = true
            var duration = 0.0
            var disc = 0
            var pdt: Double? = null
            for (p in pending) {
                when {
                    p.t.startsWith("#EXTINF:") -> duration = p.t.substring(8).substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                    p.t == "#EXT-X-DISCONTINUITY" -> disc++
                    p.t.startsWith("#EXT-X-PROGRAM-DATE-TIME:") -> pdt = parsePdt(p.t.substringAfter(':'))
                }
            }
            segs += Segment(segs.size, pending, line, url.resolve(t), duration, disc, pdt, keyState.values.toList(), mapState)
            pending = ArrayList()
        }
        val trailer = pending
        if (trailer.any { it.t == "#EXT-X-ENDLIST" }) vod = true
        if (segs.isEmpty()) return unchanged(notes)

        var t0 = 0.0
        var lastPdt: Pair<Double, Double>? = null
        for (s in segs) {
            s.start = t0
            t0 += s.duration
            val lp = lastPdt
            if (s.pdtMs == null && lp != null) s.pdtMs = lp.first + lp.second * 1000.0
            val pdt = s.pdtMs
            if (pdt != null) lastPdt = pdt to s.duration
        }
        val total = t0
        val dropLines = HashSet<Int>()

        // ---------------- explicit cue markers
        var inCue = false
        var remaining = Double.POSITIVE_INFINITY
        for (s in segs) {
            for (p in s.pre) {
                val t = p.t
                when {
                    h.cueInPrefixes.any { t.startsWith(it) } -> {
                        inCue = false; remaining = Double.POSITIVE_INFINITY
                    }
                    h.cueOutContPrefixes.any { t.startsWith(it) } -> if (!inCue) {
                        inCue = true
                        val a = attrs(t)
                        val d = a["DURATION"]?.toDoubleOrNull()
                        val e = a["ELAPSEDTIME"]?.toDoubleOrNull() ?: 0.0
                        remaining = if (d != null) d - e else Double.POSITIVE_INFINITY
                    }
                    h.cueOutPrefixes.any { t.startsWith(it) } -> {
                        inCue = true
                        val v = if (':' in t) t.substringAfter(':') else ""
                        remaining = CUE_DURATION.find(v)?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.POSITIVE_INFINITY
                    }
                    h.spliceTagPrefixes.any { t.startsWith(it) } -> {
                        val a = attrs(t)
                        val payload = if (':' in t) t.substringAfter(':') else ""
                        when {
                            a["CUE-OUT"].equals("YES", true) || a["TYPE"].equals("SpliceOut", true) -> {
                                inCue = true
                                remaining = a["DURATION"]?.toDoubleOrNull() ?: Double.POSITIVE_INFINITY
                            }
                            a["CUE-IN"].equals("YES", true) || a["TYPE"].equals("SpliceIn", true) -> {
                                inCue = false; remaining = Double.POSITIVE_INFINITY
                            }
                            else -> {
                                val info = Scte35.fromText(a["CUE"] ?: payload)
                                if (info != null && info.isAdStart && !inCue && s.pre.none { q -> h.cueOutPrefixes.any { q.t.startsWith(it) } }) {
                                    inCue = true
                                    remaining = info.durationSec ?: Double.POSITIVE_INFINITY
                                } else if (info != null && info.isAdEnd) {
                                    inCue = false; remaining = Double.POSITIVE_INFINITY
                                }
                            }
                        }
                    }
                }
            }
            if (inCue) {
                s.score += h.markerWeight
                s.explicit = true
                s.reasons += "inside an ad break signalled by SCTE-35 cue tags"
                remaining -= s.duration
                if (remaining <= 0.05) {
                    inCue = false; remaining = Double.POSITIVE_INFINITY
                }
            }
        }

        // ---------------- DATERANGE ad breaks and interstitials
        for (s in segs) {
            for (p in s.pre) {
                if (!p.t.startsWith("#EXT-X-DATERANGE")) continue
                val a = attrs(p.t)
                val cls = a["CLASS"].orEmpty()
                if (cls in h.interstitialClasses || "X-ASSET-URI" in a || "X-ASSET-LIST" in a) {
                    dropLines += p.index
                    notes += "interstitial ad '${a["ID"].orEmpty()}' removed"
                    continue
                }
                val tokens = (Tokens.split(cls) + Tokens.split(a["ID"].orEmpty())).toSet()
                val strong = tokens.any { it in r.strongDateRangeTerms }
                val weak = tokens.any { it in r.weakDateRangeTerms }
                val outInfo = a["SCTE35-OUT"]?.let { Scte35.fromText(it) }
                val cmdInfo = a["SCTE35-CMD"]?.let { Scte35.fromText(it) }
                val isAd = ("SCTE35-OUT" in a && (outInfo == null || outInfo.isAdStart || outInfo.segmentationTypes.isEmpty())) ||
                    cmdInfo?.isAdStart == true || strong || (weak && ("SCTE35-OUT" in a || "SCTE35-CMD" in a))
                if (!isAd || ("SCTE35-IN" in a && "SCTE35-OUT" !in a)) continue
                dropLines += p.index
                val dur = a["DURATION"]?.toDoubleOrNull() ?: a["PLANNED-DURATION"]?.toDoubleOrNull()
                    ?: outInfo?.durationSec ?: cmdInfo?.durationSec ?: continue
                val startMs = a["START-DATE"]?.let { parsePdt(it) }
                val label = "inside DATERANGE ad break '${a["ID"].orEmpty()}'"
                if (startMs != null && segs.all { it.pdtMs != null }) {
                    val endMs = startMs + dur * 1000.0
                    for (x in segs) {
                        val a0 = x.pdtMs!!
                        val a1 = a0 + x.duration * 1000.0
                        val overlap = minOf(a1, endMs) - maxOf(a0, startMs)
                        if (x.duration > 0 && overlap >= 0.5 * x.duration * 1000.0) {
                            x.score += h.markerWeight; x.explicit = true; x.reasons += label
                        }
                    }
                } else {
                    var acc = 0.0
                    for (x in segs.subList(s.i, segs.size)) {
                        if (acc >= dur - 0.05) break
                        x.score += h.markerWeight; x.explicit = true; x.reasons += label
                        acc += x.duration
                    }
                }
            }
        }

        // ---------------- structure: short runs between discontinuities served from elsewhere
        fun originOf(s: Segment): Pair<String, String> =
            (s.uri?.host ?: "") to TrustRegistry.dirPrefix(s.uri?.encodedPath ?: "")
        fun patternOf(s: Segment): String =
            (s.uri?.encodedPath ?: "").substringAfterLast('/').replace(DIGITS, "#")
        val originWeight = HashMap<Pair<String, String>, Double>()
        val patternWeight = HashMap<String, Double>()
        for (s in segs) {
            originWeight.merge(originOf(s), s.duration, Double::plus)
            patternWeight.merge(patternOf(s), s.duration, Double::plus)
        }
        val home = originWeight.maxByOrNull { it.value }!!.key
        val homePattern = patternWeight.maxByOrNull { it.value }!!.key
        val runs = ArrayList<List<Segment>>()
        var current = ArrayList<Segment>()
        for (s in segs) {
            if (s.discontinuities > 0 && current.isNotEmpty()) {
                runs += current
                current = ArrayList()
            }
            current.add(s)
        }
        if (current.isNotEmpty()) runs += current
        if (runs.size > 1) {
            for (run in runs) {
                val rw = HashMap<Pair<String, String>, Double>()
                run.forEach { rw.merge(originOf(it), it.duration, Double::plus) }
                val ro = rw.maxByOrNull { it.value }!!.key
                val rp = patternOf(run.first())
                val ev = Evidence()
                if (ro.first != home.first) ev.add(h.foreignHostWeight, "served from a different server (${ro.first}) than the lesson (${home.first})")
                else if (ro.second != home.second) ev.add(h.foreignPathWeight, "served from a different folder (${ro.second})")
                if (rp != homePattern) ev.add(h.namingOutlierWeight, "segment naming differs ($rp vs $homePattern)")
                if (ev.score == 0.0) continue
                val best = run.mapNotNull { s -> s.uri?.let { scorer.score(it, considerOrigin = false) } }.maxByOrNull { it.score }
                if (best != null && best.score > 0) ev.add(minOf(best.score, 2.5), best.reasons.take(3).joinToString("; "))
                val runDuration = run.sumOf { it.duration }
                if (runDuration <= h.maxTypicalAdSeconds) ev.add(h.typicalAdDurationWeight, "short run (${runDuration.toInt()}s) between discontinuities")
                for (s in run) {
                    s.score += ev.score
                    s.reasons += ev.reasons
                }
            }
        }

        // ---------------- single segments on learned ad sources
        for (s in segs) {
            val u = s.uri ?: continue
            if ((knowledge.isLearnedAdHost(u.host) || knowledge.isLearnedAdPath(u.host, u.encodedPath)) && s.score < r.t.streamRemove) {
                s.score += r.raw.url.learnedHostWeight
                s.reasons += "previously identified ad source"
            }
        }

        // ---------------- decide, with fail-safe checks
        var removed = segs.filter { it.score >= r.t.streamRemove }
        if (removed.isEmpty() && dropLines.isEmpty()) return unchanged(notes)
        if (removed.size == segs.size) {
            notes += "not confident: everything looked like an ad - left untouched"
            return unchanged(notes)
        }
        val expectedSec = (scope?.expectedDurationMs ?: 0L) / 1000.0
        fun tolerance(e: Double) = maxOf(r.t.durationToleranceSeconds, e * r.t.durationTolerancePercent / 100.0)
        if (removed.isNotEmpty()) {
            var removedSec = removed.sumOf { it.duration }
            if (vod && expectedSec > 0) {
                if (total - removedSec < expectedSec - tolerance(expectedSec)) {
                    val strict = removed.filter { it.explicit || it.score >= 1.5 }
                    if (total - strict.sumOf { it.duration } < expectedSec - tolerance(expectedSec)) {
                        notes += "not confident: removing %.1fs would cut into the %.0fs lesson - left untouched".format(removedSec, expectedSec)
                        return if (dropLines.isEmpty()) unchanged(notes) else rewrite(header, segs, emptyList(), trailer, dropLines, notes, vod, url, mediaSequence)
                    }
                    notes += "kept segments without explicit ad markers to protect the lesson length"
                    removed = strict
                    removedSec = removed.sumOf { it.duration }
                }
                val after = total - removedSec
                when {
                    Math.abs(after - expectedSec) <= tolerance(expectedSec) ->
                        notes += "stream length now matches the lesson (%.1fs vs %.0fs)".format(after, expectedSec)
                    after > expectedSec + tolerance(expectedSec) ->
                        notes += "still %.1fs longer than the lesson - possible unmarked ads left in place".format(after - expectedSec)
                }
            } else if (removedSec / total > r.t.maxStreamRemovalFraction) {
                notes += "not confident: would remove %d%% of the stream - left untouched".format((removedSec / total * 100).toInt())
                return if (dropLines.isEmpty()) unchanged(notes) else rewrite(header, segs, emptyList(), trailer, dropLines, notes, vod, url, mediaSequence)
            }
        }
        return rewrite(header, segs, removed, trailer, dropLines, notes, vod, url, mediaSequence)
    }

    private fun rewrite(
        header: List<Line>,
        segs: List<Segment>,
        removed: List<Segment>,
        trailer: List<Line>,
        dropLines: Set<Int>,
        notes: MutableList<String>,
        vod: Boolean,
        url: HttpUrl,
        mediaSequence: Long,
    ): Result {
        val r = rulesProvider()
        val removedIds = removed.map { it.i }.toHashSet()
        val ranges = ArrayList<RemovedRange>()
        var open: Segment? = null
        var openEnd = -1
        var rangeSegs = 0
        for (s in segs) {
            if (s.i in removedIds) {
                if (open != null && openEnd == s.i - 1) {
                    openEnd = s.i; rangeSegs++
                    val last = ranges.removeAt(ranges.size - 1)
                    ranges += last.copy(endSec = s.start + s.duration, segments = rangeSegs)
                } else {
                    open = s; openEnd = s.i; rangeSegs = 1
                    ranges += RemovedRange(s.start, s.start + s.duration, 1, Math.round(s.score * 100) / 100.0, s.reasons.distinct().take(4))
                }
            }
        }
        val learned = ArrayList<String>()
        for (s in removed) {
            val u = s.uri ?: continue
            if (!trust.isTrustedHost(u.host) && u.host != url.host) {
                if (s.score >= r.t.learn && knowledge.learnHost(u.host, "ad segments inside a lesson stream")) learned += u.host
            } else if (s.explicit) {
                val words = Tokens.split(u.encodedPath).toSet()
                if (words.any { it in AD_FOLDER_WORDS }) {
                    val dir = TrustRegistry.dirPrefix(u.encodedPath)
                    if (knowledge.learnPath(u.host, dir, "ad folder on the lesson server")) learned += u.host + dir
                }
            }
        }

        val out = ArrayList<String>()
        header.forEach { out += it.raw }
        if (!vod && removedIds.isNotEmpty()) {
            val key = url.newBuilder().query(null).build().toString()
            val state = liveState.getOrPut(key) { ConcurrentHashMap.newKeySet() }
            for (s in segs) if (s.i in removedIds) state += mediaSequence + s.i
            val firstKept = segs.firstOrNull { it.i !in removedIds }
            if (firstKept != null) {
                val original = mediaSequence + firstKept.i
                val remapped = original - state.count { it < original }
                for (i in out.indices) if (out[i].trim().startsWith("#EXT-X-MEDIA-SEQUENCE:")) out[i] = "#EXT-X-MEDIA-SEQUENCE:$remapped"
            }
        }
        var pendingDisc = 0
        val carry = ArrayList<String>()
        var outKey: List<String> = emptyList()
        var outMap: String? = null
        var markers = 0
        var removedSegments = 0
        var removedSeconds = 0.0
        for (s in segs) {
            if (s.i in removedIds) {
                for (p in s.pre) {
                    val t = p.t
                    when {
                        t == "#EXT-X-DISCONTINUITY" -> pendingDisc++
                        t.startsWith("#EXT-X-DATERANGE") && p.index !in dropLines -> carry += p.raw
                        t.isEmpty() || SEGMENT_TAGS.any { t.startsWith(it) } || t.startsWith("#EXT-X-KEY") ||
                            t.startsWith("#EXT-X-MAP") || t.startsWith("#EXT-X-DATERANGE") || isMarker(t, r) -> {
                            if (isMarker(t, r) || t.startsWith("#EXT-X-DATERANGE")) markers++
                        }
                        t.startsWith("#") && !t.startsWith("#EXT") -> Unit
                        else -> carry += p.raw
                    }
                }
                removedSegments++
                removedSeconds += s.duration
                continue
            }
            out += carry
            carry.clear()
            repeat(pendingDisc) { out += "#EXT-X-DISCONTINUITY" }
            pendingDisc = 0
            if (removedIds.isNotEmpty()) {
                if (s.keyLines != outKey) {
                    if (s.keyLines.isNotEmpty()) out += s.keyLines else if (outKey.isNotEmpty()) out += "#EXT-X-KEY:METHOD=NONE"
                    outKey = s.keyLines
                }
                if (s.mapLine != null && s.mapLine != outMap) {
                    out += s.mapLine
                    outMap = s.mapLine
                }
            }
            for (p in s.pre) {
                val t = p.t
                if (removedIds.isNotEmpty() && (t.startsWith("#EXT-X-KEY") || t.startsWith("#EXT-X-MAP"))) continue
                if (p.index in dropLines || (removedIds.isNotEmpty() && isMarker(t, r))) {
                    markers++
                    continue
                }
                out += p.raw
            }
            out += s.uriLine.raw
        }
        if (!vod) repeat(pendingDisc) { out += "#EXT-X-DISCONTINUITY" }
        out += carry
        for (p in trailer) {
            if (isMarker(p.t, r)) {
                markers++
                continue
            }
            out += p.raw
        }
        return Result(out.joinToString("\n"), false, removedSegments, removedSeconds, markers, ranges, notes, learned)
    }

    private fun sanitizeMaster(lines: List<Line>, url: HttpUrl): Result {
        val r = rulesProvider()
        val out = ArrayList<String>()
        var removed = 0
        for (line in lines) {
            val t = line.t
            if (t.isNotEmpty() && !t.startsWith("#")) url.resolve(t)?.let { trust.extendScope(url, it) }
            if (t.startsWith("#EXT-X-MEDIA") && "URI=" in t) attrs(t)["URI"]?.let { u -> url.resolve(u)?.let { trust.extendScope(url, it) } }
            if (t.startsWith("#EXT-X-SESSION-DATA")) {
                val id = attrs(t)["DATA-ID"].orEmpty()
                if (Tokens.split(id).any { it in r.strongDateRangeTerms }) {
                    removed++
                    continue
                }
            }
            if (t.startsWith("#EXT-X-DATERANGE")) {
                val a = attrs(t)
                if (a["CLASS"].orEmpty() in r.hls.interstitialClasses || "X-ASSET-URI" in a || "X-ASSET-LIST" in a) {
                    removed++
                    continue
                }
            }
            out += line.raw
        }
        return Result(if (removed > 0) out.joinToString("\n") else null, true, 0, 0.0, removed, emptyList(), emptyList(), emptyList())
    }

    private fun isMarker(t: String, r: CompiledRules): Boolean {
        val h = r.hls
        return h.cueOutContPrefixes.any { t.startsWith(it) } || h.cueOutPrefixes.any { t.startsWith(it) } ||
            h.cueInPrefixes.any { t.startsWith(it) } || h.spliceTagPrefixes.any { t.startsWith(it) } ||
            h.markerOnlyPrefixes.any { t.startsWith(it) }
    }

    private fun unchanged(notes: List<String>) = Result(null, false, 0, 0.0, 0, emptyList(), notes, emptyList())

    companion object {
        private val HEADER_TAGS = listOf(
            "#EXTM3U", "#EXT-X-VERSION", "#EXT-X-TARGETDURATION", "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-DISCONTINUITY-SEQUENCE",
            "#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-START", "#EXT-X-SERVER-CONTROL",
            "#EXT-X-PART-INF", "#EXT-X-ALLOW-CACHE", "#EXT-X-I-FRAMES-ONLY", "#EXT-X-DEFINE",
        )
        private val SEGMENT_TAGS = listOf("#EXTINF", "#EXT-X-BYTERANGE", "#EXT-X-PROGRAM-DATE-TIME", "#EXT-X-GAP", "#EXT-X-BITRATE")
        private val AD_FOLDER_WORDS = setOf("ad", "ads", "advert", "sponsor", "promo", "commercial", "spots", "creative")
        private val ATTR = Regex("([A-Za-z0-9-]+)=(\"[^\"]*\"|[^,]*)")
        private val CUE_DURATION = Regex("(?:DURATION=)?([0-9]+(?:\\.[0-9]+)?)")
        private val DIGITS = Regex("\\d+")
        private val PDT_NO_COLON = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss[.SSS]Z")

        /** Attribute list of a tag; keys are upper-cased (HLS is case-sensitive, but real playlists vary). */
        fun attrs(line: String): Map<String, String> {
            val i = line.indexOf(':')
            if (i < 0) return emptyMap()
            val map = HashMap<String, String>()
            for (m in ATTR.findAll(line.substring(i + 1))) map[m.groupValues[1].uppercase()] = m.groupValues[2].trim('"')
            return map
        }

        fun parsePdt(text: String): Double? {
            val s = text.trim()
            return try {
                OffsetDateTime.parse(s).toInstant().toEpochMilli().toDouble()
            } catch (_: Exception) {
                try {
                    OffsetDateTime.parse(s, PDT_NO_COLON).toInstant().toEpochMilli().toDouble()
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
}
