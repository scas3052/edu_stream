package org.edustream.adguard.detect

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.edustream.adguard.learn.AdKnowledge
import org.edustream.adguard.rules.CompiledRules
import org.edustream.adguard.trust.TrustRegistry

/**
 * Scores how much a URL looks like an ad, ad tag, tracking pixel or beacon - from its shape alone:
 * ad-tech vocabulary in the server name and path, ad-tag query parameters, pixel-style file names,
 * unfilled ad macros such as [CACHEBUSTER], whether the server is a known lesson server, and what was learned.
 */
class UrlScorer(
    private val rules: () -> CompiledRules,
    private val trust: TrustRegistry,
    private val knowledge: AdKnowledge,
) {
    fun looksLikeUrl(s: String): Boolean {
        val t = s.trim()
        return t.startsWith("http://") || t.startsWith("https://") || t.startsWith("//")
    }

    fun parse(raw: String): HttpUrl? {
        val s = raw.trim()
        return (if (s.startsWith("//")) "https:$s" else s).toHttpUrlOrNull()
    }

    fun score(raw: String, considerOrigin: Boolean = true): Evidence {
        val url = parse(raw) ?: return Evidence()
        return score(url, raw.trim(), considerOrigin)
    }

    fun score(url: HttpUrl, rawText: String = url.toString(), considerOrigin: Boolean = true): Evidence {
        val r = rules()
        val ev = Evidence()
        val host = url.host.lowercase()

        if (r.macroRegexes.any { it.containsMatchIn(rawText) }) ev.add(r.raw.url.macroWeight, "ad macro placeholder in the URL")
        if (knowledge.isLearnedAdHost(host)) ev.add(r.raw.url.learnedHostWeight, "previously identified ad source ($host)")
        val path = url.encodedPath
        if (knowledge.isLearnedAdPath(host, path)) ev.add(r.raw.url.learnedPathWeight, "previously identified ad folder")

        val labels = host.split('.').let { if (it.size > 1) it.dropLast(1) else it }
        val hostTokens = labels.flatMap { Tokens.split(it) }.filter { it !in r.hostIgnore }
        val hm = r.hostMatcher.match(hostTokens)
        if (hm.weight > 0) ev.add(minOf(1.0, hm.weight), "server name suggests ads/tracking (${hm.terms.joinToString()})")

        val segments = url.pathSegments.filter { it.isNotEmpty() }
        val last = segments.lastOrNull()?.lowercase().orEmpty()
        if (last.isNotEmpty() && r.fileNameRegexes.any { it.containsMatchIn(last) }) {
            ev.add(r.raw.url.fileNameWeight, "tracking-pixel style resource '$last'")
        }
        val pm = r.pathMatcher.match(segments.flatMap { Tokens.split(it) })
        if (pm.weight > 0) ev.add(minOf(1.0, pm.weight), "ad/tracking words in the path (${pm.terms.joinToString()})")

        var q = 0.0
        val qTerms = ArrayList<String>()
        for (i in 0 until url.querySize) {
            val name = url.queryParameterName(i).lowercase()
            var w = r.queryKeys[name] ?: 0.0
            if (w == 0.0 && name.startsWith("utm_")) w = 0.6
            if (w != 0.0) {
                q += w
                qTerms += name
            }
            val value = url.queryParameterValue(i)
            if (!value.isNullOrEmpty() && value.length <= 32) {
                for (t in Tokens.split(value)) {
                    val vw = r.queryValues[t] ?: 0.0
                    if (vw != 0.0) {
                        q += vw
                        qTerms += "$name=$t"
                        break
                    }
                }
            }
        }
        if (q > 0) ev.add(minOf(1.0, q), "ad-tag / tracking parameters (${qTerms.joinToString()})")

        if (considerOrigin) {
            if (trust.isTrustedHost(host)) ev.add(r.raw.url.trustedOriginWeight, "lesson / API server")
            else ev.add(r.raw.url.foreignOriginWeight, "third-party server")
        }
        return ev.clampAtZero()
    }
}
