package org.edustream.adguard.stream

import okhttp3.HttpUrl
import org.edustream.adguard.detect.Evidence
import org.edustream.adguard.detect.Tokens
import org.edustream.adguard.detect.UrlScorer
import org.edustream.adguard.rules.CompiledRules
import org.edustream.adguard.trust.TrustRegistry
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.io.StringWriter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * Layer 3 for DASH: removes ad periods from static (on-demand) multi-period manifests - the way server-side ad
 * insertion stitches ads into DASH. Evidence: SCTE-35 event streams, ad words in period ids, a different server or
 * folder than the lesson periods, ad-like media URLs and learned ad sources. Following periods are re-timed and the
 * presentation duration shortened. Live (dynamic) manifests are left to the playback safety net.
 */
class DashAdSanitizer(
    private val rulesProvider: () -> CompiledRules,
    private val scorer: UrlScorer,
) {
    class Result(val text: String?, val removedPeriods: Int, val removedSeconds: Double, val notes: List<String>, val reasons: List<String>) {
        val changed: Boolean get() = text != null
    }

    private class Period(val el: Element, val index: Int, val id: String, var startSec: Double?, var durationSec: Double?, val urls: List<HttpUrl>) {
        val ev = Evidence()
    }

    fun sanitize(text: String, url: HttpUrl, scope: TrustRegistry.PlaybackScope?): Result {
        val notes = ArrayList<String>()
        val r = rulesProvider()
        val doc = try {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = true
            f.isExpandEntityReferences = false
            try {
                f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            } catch (_: Exception) {
            }
            f.newDocumentBuilder().parse(InputSource(StringReader(text)))
        } catch (_: Exception) {
            return Result(null, 0, 0.0, listOf("manifest could not be parsed - passed through"), emptyList())
        }
        val mpd = doc.documentElement ?: return Result(null, 0, 0.0, notes, emptyList())
        if (nameOf(mpd) != "MPD") return Result(null, 0, 0.0, notes, emptyList())
        if (mpd.getAttribute("type") == "dynamic") {
            return Result(null, 0, 0.0, listOf("live DASH manifest: left for the playback safety net"), emptyList())
        }
        val periodEls = children(mpd, "Period")
        if (periodEls.size < 2) return Result(null, 0, 0.0, notes, emptyList())

        val mpdBase = children(mpd, "BaseURL").firstOrNull()?.textContent?.trim()?.let { url.resolve(it) } ?: url
        val total = parseDuration(mpd.getAttribute("mediaPresentationDuration"))
        val periods = periodEls.mapIndexed { i, el ->
            val base = children(el, "BaseURL").firstOrNull()?.textContent?.trim()?.let { mpdBase.resolve(it) } ?: mpdBase
            val urls = ArrayList<HttpUrl>()
            urls += base
            descendants(el, "BaseURL").forEach { b -> base.resolve(b.textContent.trim())?.let { urls += it } }
            descendants(el, "SegmentTemplate").forEach { st ->
                for (attr in listOf("media", "initialization")) {
                    val v = st.getAttribute(attr)
                    if (v.isNotEmpty()) base.resolve(v.replace(TEMPLATE_VAR, "0"))?.let { urls += it }
                }
            }
            Period(el, i, el.getAttribute("id"), parseDuration(el.getAttribute("start")), parseDuration(el.getAttribute("duration")), urls.distinct())
        }
        for ((i, p) in periods.withIndex()) {
            if (p.durationSec == null) {
                val next = periods.getOrNull(i + 1)?.startSec
                val start = p.startSec
                p.durationSec = when {
                    next != null && start != null -> next - start
                    i == periods.size - 1 && total != null && start != null -> total - start
                    else -> null
                }
            }
        }

        // dominant (lesson) origin = origin of the longest periods
        val weight = HashMap<Pair<String, String>, Double>()
        for (p in periods) {
            val u = p.urls.firstOrNull() ?: continue
            weight.merge(u.host to TrustRegistry.dirPrefix(u.encodedPath), p.durationSec ?: 0.0, Double::plus)
        }
        val home = weight.maxByOrNull { it.value }?.key
        val longest = periods.maxByOrNull { it.durationSec ?: 0.0 }

        for (p in periods) {
            val idTokens = Tokens.split(p.id)
            if (idTokens.any { it in r.dashAdTerms }) p.ev.add(1.0, "period id '${p.id}' names an ad")
            for (es in children(p.el, "EventStream")) {
                val scheme = es.getAttribute("schemeIdUri")
                if (r.raw.dash.scte35Schemes.none { scheme.startsWith(it) }) continue
                var signalled = false
                for (e in descendants(es, "SpliceInsert")) if (e.getAttribute("outOfNetworkIndicator") == "true") signalled = true
                for (b in descendants(es, "Binary")) if (Scte35.fromText(b.textContent)?.isAdStart == true) signalled = true
                p.ev.add(if (signalled) 1.5 else 0.6, if (signalled) "SCTE-35 ad break signalled in this period" else "SCTE-35 events in this period")
            }
            val u = p.urls.firstOrNull()
            if (home != null && u != null && p !== longest) {
                if (u.host != home.first) p.ev.add(0.4, "served from a different server (${u.host})")
                else if (TrustRegistry.dirPrefix(u.encodedPath) != home.second) p.ev.add(0.25, "served from a different folder")
            }
            if (p !== longest) {
                val best = p.urls.map { scorer.score(it, considerOrigin = false) }.maxByOrNull { it.score }
                if (best != null && best.score > 0) p.ev.add(minOf(best.score, 2.5), best.reasons.take(3).joinToString("; "))
                val d = p.durationSec
                if (d != null && d <= r.hls.maxTypicalAdSeconds) p.ev.add(0.1, "short period (${d.toInt()}s)")
            }
        }
        var removed = periods.filter { it !== longest && it.ev.score >= r.t.streamRemove && it.durationSec != null }
        if (removed.isEmpty()) return Result(null, 0, 0.0, notes, emptyList())
        val totalSec = total ?: periods.sumOf { it.durationSec ?: 0.0 }
        var removedSec = removed.sumOf { it.durationSec ?: 0.0 }
        val expected = (scope?.expectedDurationMs ?: 0L) / 1000.0
        val tol = maxOf(r.t.durationToleranceSeconds, expected * r.t.durationTolerancePercent / 100.0)
        if (expected > 0 && totalSec - removedSec < expected - tol) {
            removed = removed.filter { it.ev.score >= 1.5 }
            removedSec = removed.sumOf { it.durationSec ?: 0.0 }
            if (removed.isEmpty() || totalSec - removedSec < expected - tol) {
                return Result(null, 0, 0.0, listOf("not confident: removing ad periods would cut into the lesson - left untouched"), emptyList())
            }
        } else if (expected <= 0 && totalSec > 0 && removedSec / totalSec > r.t.maxStreamRemovalFraction) {
            return Result(null, 0, 0.0, listOf("not confident: would remove most of the stream - left untouched"), emptyList())
        }

        val removedSet = removed.toSet()
        var shift = 0.0
        for (p in periods) {
            if (p in removedSet) {
                shift += p.durationSec ?: 0.0
                continue
            }
            val start = p.startSec
            if (shift > 0 && start != null && p.el.hasAttribute("start")) p.el.setAttribute("start", formatDuration(start - shift))
        }
        removed.forEach { mpd.removeChild(it.el) }
        if (total != null) mpd.setAttribute("mediaPresentationDuration", formatDuration(total - removedSec))
        if (expected > 0) notes += "stream length now %.1fs (lesson %.0fs)".format(totalSec - removedSec, expected)
        val out = StringWriter()
        val transformer = TransformerFactory.newInstance().newTransformer()
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        transformer.transform(DOMSource(doc), StreamResult(out))
        return Result(out.toString(), removed.size, removedSec, notes, removed.flatMap { it.ev.reasons }.distinct().take(6))
    }

    private fun nameOf(e: Element): String = e.localName ?: e.nodeName.substringAfter(':')

    private fun children(e: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        val nodes = e.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && nameOf(n) == name) out += n
        }
        return out
    }

    private fun descendants(e: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        val nodes = e.getElementsByTagNameNS("*", name)
        for (i in 0 until nodes.length) (nodes.item(i) as? Element)?.let { out += it }
        if (out.isEmpty()) {
            val plain = e.getElementsByTagName(name)
            for (i in 0 until plain.length) (plain.item(i) as? Element)?.let { out += it }
        }
        return out
    }

    companion object {
        private val TEMPLATE_VAR = Regex("\\$[A-Za-z]*(%0\\d+d)?\\$")
        private val ISO = Regex("^P(?:(\\d+(?:\\.\\d+)?)D)?(?:T(?:(\\d+(?:\\.\\d+)?)H)?(?:(\\d+(?:\\.\\d+)?)M)?(?:(\\d+(?:\\.\\d+)?)S)?)?$")

        fun parseDuration(text: String?): Double? {
            if (text.isNullOrBlank()) return null
            val m = ISO.matchEntire(text.trim()) ?: return null
            val (d, h, min, s) = m.destructured
            return (d.toDoubleOrNull() ?: 0.0) * 86400 + (h.toDoubleOrNull() ?: 0.0) * 3600 +
                (min.toDoubleOrNull() ?: 0.0) * 60 + (s.toDoubleOrNull() ?: 0.0)
        }

        fun formatDuration(sec: Double): String = String.format(Locale.US, "PT%.3fS", maxOf(0.0, sec))
    }
}
