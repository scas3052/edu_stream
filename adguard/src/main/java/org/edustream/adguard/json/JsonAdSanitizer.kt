package org.edustream.adguard.json

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.edustream.adguard.detect.Evidence
import org.edustream.adguard.detect.Tokens
import org.edustream.adguard.detect.UrlScorer
import org.edustream.adguard.learn.AdKnowledge
import org.edustream.adguard.rules.CompiledRules
import java.util.IdentityHashMap

/**
 * Layer 1 - cleans API responses before the app uses them.
 *
 * Works on any JSON shape without knowing field names:
 *  1. finds the lessons (objects with an id, a title and a video/duration/thumbnail) and protects their fields;
 *  2. scores every other value for ad evidence (field-name vocabulary, ad flags/types, VAST/VMAP markup,
 *     ad-tag and tracking-pixel URLs, ad containers, things learned earlier);
 *  3. removes only what crosses the threshold. It only ever deletes - it never adds or changes a value, and it
 *     never touches access-control, error or paging fields - so it cannot unlock content.
 */
class JsonAdSanitizer(
    private val rulesProvider: () -> CompiledRules,
    private val scorer: UrlScorer,
    private val knowledge: AdKnowledge,
) {
    data class Removal(
        val path: String,
        val key: String?,
        val kind: Kind,
        val score: Double,
        val reasons: List<String>,
        val preview: String,
        val urls: List<String>,
        val ownerContentId: String?,
    ) {
        enum class Kind { FIELD, ITEM, VALUE, CONTAINER }
    }

    data class ContentItem(val id: String, val hosts: Set<String>)
    data class DeclaredAdBreak(val contentId: String, val startSec: Double, val durationSec: Double)

    class Result(
        val output: JsonElement,
        val removals: List<Removal>,
        val contentItems: List<ContentItem>,
        val declaredBreaks: List<DeclaredAdBreak>,
    ) {
        val changed: Boolean get() = removals.isNotEmpty()
    }

    private class Ctx(val r: CompiledRules) {
        val content = IdentityHashMap<JsonObject, String>()
        val itemMemo = IdentityHashMap<JsonObject, Evidence>()
        val memberMemo = IdentityHashMap<JsonObject, LinkedHashMap<String, Evidence>>()
        val removals = ArrayList<Removal>()
        val declared = ArrayList<DeclaredAdBreak>()
    }

    fun sanitize(root: JsonElement): Result {
        val ctx = Ctx(rulesProvider())
        discover(root, ctx, 0)
        val out: JsonElement = when (root) {
            is JsonObject -> cleanObject(root, "$", ctx, 0, null, isRoot = true) ?: root
            is JsonArray -> cleanArray(root, "$", ctx, 0, null)
            else -> root
        }
        val items = ArrayList<ContentItem>()
        collectContent(out, ctx, items, 0)
        return Result(out, ctx.removals.toList(), items, ctx.declared.toList())
    }

    // ------------------------------------------------------------------ discovery

    private fun keyIndex(obj: JsonObject): Map<String, String> {
        val m = HashMap<String, String>(obj.size * 2)
        for (k in obj.keys) m.putIfAbsent(Tokens.normalizeKey(k), k)
        return m
    }

    private fun isContentLike(obj: JsonObject, r: CompiledRules): Boolean {
        val nk = keyIndex(obj)
        val idKey = r.contentId.firstOrNull { it in nk }?.let { nk[it] } ?: return false
        val idValue = obj[idKey] as? JsonPrimitive ?: return false
        if (idValue is JsonNull || idValue.booleanOrNull != null && !idValue.isString || idValue.content.isBlank()) return false
        val hasTitle = r.contentTitle.any { a ->
            val k = nk[a] ?: return@any false
            val v = obj[k]
            v is JsonPrimitive && v.isString && v.content.isNotBlank()
        }
        if (!hasTitle) return false
        val hasMedia = r.contentMedia.any { a ->
            val k = nk[a] ?: return@any false
            when (val v = obj[k]) {
                is JsonObject, is JsonArray -> true
                is JsonPrimitive -> v.isString && scorer.looksLikeUrl(v.content)
                else -> false
            }
        }
        val hasDuration = r.contentDuration.any { it in nk }
        val hasThumb = r.contentThumb.any { it in nk }
        return hasMedia || hasDuration || hasThumb
    }

    private fun contentId(obj: JsonObject, r: CompiledRules): String? {
        val nk = keyIndex(obj)
        for (a in r.contentId) {
            val k = nk[a] ?: continue
            return (obj[k] as? JsonPrimitive)?.content
        }
        return null
    }

    private fun entityLike(obj: JsonObject, r: CompiledRules): Boolean {
        for (k in obj.keys) {
            val n = Tokens.normalizeKey(k)
            if (n in r.contentId || n in r.contentTitle) return true
        }
        return false
    }

    private fun discover(node: JsonElement, ctx: Ctx, depth: Int) {
        if (depth > MAX_DEPTH) return
        when (node) {
            is JsonObject -> {
                if (isContentLike(node, ctx.r)) contentId(node, ctx.r)?.let { ctx.content[node] = it }
                for (v in node.values) discover(v, ctx, depth + 1)
            }
            is JsonArray -> for (v in node) discover(v, ctx, depth + 1)
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ scoring

    fun keyScore(key: String): Double = rulesProvider().keyMatcher.match(Tokens.split(key)).weight

    private fun scoreString(s: String, r: CompiledRules): Evidence {
        val ev = Evidence()
        val t = s.trim()
        if (t.isEmpty()) return ev
        if (r.markupRegexes.any { it.containsMatchIn(t) }) {
            ev.add(r.raw.markup.adMarkupWeight, "ad markup (VAST/VMAP document)")
        } else if ('<' in t && '>' in t) {
            if (r.htmlHintRegexes.any { it.containsMatchIn(t) }) ev.add(r.raw.markup.htmlAdHintWeight, "HTML with ad / banner markup")
            val urls = URL_IN_TEXT.findAll(t).map { it.value }.take(10).toList()
            if (urls.isNotEmpty()) {
                val best = urls.map { scorer.score(it) }.maxByOrNull { it.score }
                if (best != null && best.score > 0) {
                    ev.add(best.score * 0.8, "links inside the markup: " + best.reasons.take(2).joinToString("; "))
                }
            }
        }
        if (scorer.looksLikeUrl(t)) ev.merge(scorer.score(t))
        return ev
    }

    private fun flagValue(v: JsonElement): Boolean? {
        if (v !is JsonPrimitive || v is JsonNull) return null
        if (!v.isString) {
            v.booleanOrNull?.let { return it }
            return when (v.content) {
                "0", "0.0" -> false
                "1", "1.0" -> true
                else -> null
            }
        }
        return when (v.content.lowercase()) {
            "true", "yes", "1" -> true
            "false", "no", "0" -> false
            else -> null
        }
    }

    private fun typeEvidence(obj: JsonObject, r: CompiledRules): Evidence {
        val ev = Evidence()
        for ((k, v) in obj) {
            if (Tokens.normalizeKey(k) !in r.typeKeys) continue
            if (v !is JsonPrimitive || !v.isString) continue
            val vt = Tokens.split(v.content)
            if (vt.isNotEmpty() && vt.size <= 3 &&
                (Tokens.normalizeKey(v.content) in r.adTypeValues || vt.first() in r.adTypeValues || vt.last() in r.adTypeValues)
            ) {
                ev.add(1.4, "declares itself an ad ($k=\"${v.content}\")")
            }
        }
        return ev
    }

    private fun vastEvidence(obj: JsonObject, r: CompiledRules): Evidence {
        val hits = obj.keys.count { Tokens.normalizeKey(it) in r.vastKeys }
        return if (hits >= 2) Evidence(1.5, listOf("VAST-like structure ($hits ad fields)")) else Evidence()
    }

    private fun explicit(obj: JsonObject, r: CompiledRules): Evidence {
        val ev = Evidence()
        for ((k, v) in obj) {
            val fv = flagValue(v) ?: continue
            if (keyScore(k) >= 0.9) {
                if (fv) ev.add(1.5, "marked as an ad ($k=$v)") else ev.add(-0.5, "explicitly not an ad ($k=$v)")
            }
        }
        ev.merge(typeEvidence(obj, r))
        ev.merge(vastEvidence(obj, r))
        return ev
    }

    private fun mediaUrlOf(obj: JsonObject, r: CompiledRules): String? {
        val nk = keyIndex(obj)
        for (a in r.contentMedia) {
            val k = nk[a] ?: continue
            val v = obj[k]
            if (v is JsonPrimitive && v.isString && scorer.looksLikeUrl(v.content)) return v.content
        }
        return null
    }

    /** An object standing on its own: an array element or a lesson. */
    private fun scoreItem(obj: JsonObject, ctx: Ctx, depth: Int): Evidence {
        ctx.itemMemo[obj]?.let { return it }
        val r = ctx.r
        val ev = Evidence()
        if (ctx.content.containsKey(obj)) {
            ev.merge(explicit(obj, r))
            mediaUrlOf(obj, r)?.let { mu ->
                val m = scorer.score(mu)
                if (m.score >= 1.2) ev.add(m.score, "its video is an ad: " + m.reasons.take(3).joinToString("; "))
            }
        } else {
            if (entityLike(obj, r)) ev.merge(explicit(obj, r)) else {
                ev.merge(vastEvidence(obj, r))
                ev.merge(typeEvidence(obj, r))
            }
            ev.merge(aggregate(obj, ctx, depth))
        }
        ctx.itemMemo[obj] = ev
        return ev
    }

    private fun hasPayload(v: JsonElement, r: CompiledRules): Boolean =
        collectUrls(v, ArrayList()).isNotEmpty() ||
            (v is JsonPrimitive && v.isString && r.markupRegexes.any { it.containsMatchIn(v.content) })

    private fun isScalar(v: JsonElement): Boolean = when (v) {
        is JsonNull -> true
        is JsonPrimitive -> !v.isString || (!scorer.looksLikeUrl(v.content) && v.content.length < 200)
        else -> false
    }

    /** Member scores for an object, including the "sits next to confirmed ad tracking" boost. */
    private fun memberScores(obj: JsonObject, ctx: Ctx, depth: Int): LinkedHashMap<String, Evidence> {
        ctx.memberMemo[obj]?.let { return it }
        val r = ctx.r
        val scores = LinkedHashMap<String, Evidence>()
        for ((k, v) in obj) {
            if (Tokens.normalizeKey(k) in r.protectedKeys) continue
            scores[k] = scoreMember(k, v, ctx, depth + 1)
        }
        if (scores.values.any { it.score >= 1.5 }) {
            for ((k, e) in scores) {
                val v = obj[k]
                if (e.score < r.t.removeMember && e.score >= 0.5 && v is JsonPrimitive && v.isString && scorer.looksLikeUrl(v.content)) {
                    val host = scorer.parse(v.content)?.host ?: continue
                    if (!isTrusted(host)) e.add(0.5, "sits next to confirmed ad tracking")
                }
            }
        }
        ctx.memberMemo[obj] = scores
        return scores
    }

    private fun isTrusted(host: String): Boolean = trustCheck(host)

    /** Injected by AdGuard so that the sanitizer and the URL scorer share one notion of "trusted". */
    var trustCheck: (String) -> Boolean = { false }

    private fun aggregate(obj: JsonObject, ctx: Ctx, depth: Int): Evidence {
        val r = ctx.r
        val ev = Evidence()
        val scores = memberScores(obj, ctx, depth)
        if (scores.isEmpty()) return ev
        val values = scores.values.map { it.score.coerceIn(0.0, 1.0) }
        val max = scores.values.maxOf { it.score }
        val avg = values.sum() / values.size
        val removed = scores.filter { it.value.score >= r.t.removeMember }.keys
        val payload = removed.filter { k -> obj[k]?.let { hasPayload(it, r) } == true }
        val kept = scores.keys - removed
        if (payload.isNotEmpty() && removed.size >= kept.size && scores.size >= 2 && kept.all { k -> obj[k]?.let { isScalar(it) } == true }) {
            ev.add(maxOf(1.0, minOf(max, 2.0)), "ad container: ${payload.size} ad link(s) plus ${kept.size} setting(s)")
            return ev
        }
        when {
            avg >= 0.75 && max >= r.t.removeMember ->
                ev.add(maxOf(1.0, avg * 1.5), "${values.count { it >= 1.0 }} of ${values.size} fields are ad-related")
            avg >= 0.5 && max >= r.t.removeMember -> ev.add(0.7, "about half of the fields are ad-related")
            avg > 0 -> ev.add(avg * 0.5, "")
        }
        return ev
    }

    private fun scoreMember(key: String, value: JsonElement, ctx: Ctx, depth: Int): Evidence {
        val r = ctx.r
        val nk = Tokens.normalizeKey(key)
        val ev = Evidence()
        val tokens = Tokens.split(key)
        val km = r.keyMatcher.match(tokens)
        if (km.weight > 0) ev.add(km.weight, "ad-related field name '$key' (${km.terms.joinToString()})")
        if (knowledge.isLearnedKey(nk)) ev.add(1.0, "field '$key' was identified as an ad container before")
        val vs = scoreValue(value, ctx, depth)
        ev.merge(vs)
        if (km.weight >= 0.5 && vs.score >= 0.3) ev.add(0.2, "name and content agree")
        if (nk in r.protective || tokens.any { it in r.protective }) ev.scale(0.3, "educational / structural field name")
        return ev
    }

    private fun scoreValue(v: JsonElement, ctx: Ctx, depth: Int): Evidence {
        if (depth > MAX_DEPTH) return Evidence()
        return when (v) {
            is JsonPrimitive -> if (v.isString) scoreString(v.content, ctx.r) else Evidence()
            is JsonArray -> scoreArray(v, ctx, depth)
            is JsonObject -> if (ctx.content.containsKey(v)) scoreItem(v, ctx, depth) else scoreObjectValue(v, ctx, depth)
        }
    }

    private fun scoreObjectValue(obj: JsonObject, ctx: Ctx, depth: Int): Evidence {
        val r = ctx.r
        val ev = Evidence()
        if (entityLike(obj, r)) ev.merge(explicit(obj, r)) else {
            ev.merge(vastEvidence(obj, r))
            ev.merge(typeEvidence(obj, r))
        }
        ev.merge(aggregate(obj, ctx, depth))
        return ev
    }

    private fun scoreArray(arr: JsonArray, ctx: Ctx, depth: Int): Evidence {
        if (arr.isEmpty()) return Evidence()
        val r = ctx.r
        var total = 0
        var ads = 0
        var reasons: List<String> = emptyList()
        for (el in arr.take(50)) {
            total++
            val (s, threshold) = when (el) {
                is JsonObject -> scoreItem(el, ctx, depth + 1) to (if (ctx.content.containsKey(el)) r.t.removeContentItem else r.t.removeMember)
                is JsonPrimitive -> if (el.isString) scoreString(el.content, r) to r.t.removeMember else continue
                is JsonArray -> scoreArray(el, ctx, depth + 1) to r.t.removeMember
            }
            if (s.score >= threshold) {
                ads++
                if (reasons.isEmpty()) reasons = s.reasons.take(2)
            }
        }
        if (total > 0 && ads.toDouble() / total >= 0.5) {
            return Evidence(1.0 + 0.5 * ads / total, listOf("$ads of $total entries are ads") + reasons)
        }
        return Evidence()
    }

    // ------------------------------------------------------------------ cleaning

    private fun record(ctx: Ctx, path: String, key: String?, value: JsonElement, ev: Evidence, owner: String?, kind: Removal.Kind) {
        val urls = collectUrls(value, ArrayList())
        ctx.removals += Removal(
            path = path,
            key = key,
            kind = kind,
            score = Math.round(ev.score * 100) / 100.0,
            reasons = ev.reasons.filter { it.isNotBlank() }.take(6),
            preview = preview(value),
            urls = urls,
            ownerContentId = owner,
        )
        if (owner != null) harvest(value, owner, ctx, 0)
    }

    private fun cleanValue(v: JsonElement, path: String, ctx: Ctx, depth: Int, owner: String?): JsonElement? {
        if (depth > MAX_DEPTH) return v
        return when (v) {
            is JsonObject -> cleanObject(v, path, ctx, depth, owner)
            is JsonArray -> cleanArray(v, path, ctx, depth, owner)
            else -> v
        }
    }

    private fun cleanObject(obj: JsonObject, path: String, ctx: Ctx, depth: Int, ownerIn: String?, isRoot: Boolean = false): JsonObject? {
        val r = ctx.r
        val isContent = ctx.content.containsKey(obj)
        val owner = if (isContent) ctx.content[obj] else ownerIn
        val scores = if (isContent) null else memberScores(obj, ctx, depth)
        val out = LinkedHashMap<String, JsonElement>()
        var changed = false
        val startIndex = ctx.removals.size
        var removedPayload = 0
        var removed = 0
        for ((k, v) in obj) {
            val nk = Tokens.normalizeKey(k)
            val childPath = "$path.$k"
            if (nk in r.protectedKeys) {
                out[k] = v
                continue
            }
            if (isContent && nk in r.contentCore) {
                if (nk in r.contentContainers && (v is JsonObject || v is JsonArray)) {
                    val nv = cleanValue(v, childPath, ctx, depth + 1, owner)
                    if (nv == null) {
                        changed = true
                        continue
                    }
                    if (nv !== v) changed = true
                    out[k] = nv
                } else {
                    out[k] = v
                }
                continue
            }
            val ev = scores?.get(k) ?: scoreMember(k, v, ctx, depth + 1)
            if (ev.score >= r.t.removeMember) {
                record(ctx, childPath, k, v, ev, owner, Removal.Kind.FIELD)
                changed = true
                removed++
                if (hasPayload(v, r)) removedPayload++
                continue
            }
            val nv = cleanValue(v, childPath, ctx, depth + 1, owner)
            if (nv == null) {
                changed = true
                removed++
                removedPayload++
                continue
            }
            if (nv !== v) changed = true
            out[k] = nv
        }
        if (!isRoot && !isContent && removedPayload >= 1 && removed >= out.size && obj.size >= 2 && out.values.all { isScalar(it) }) {
            // Only scalar leftovers of an ad container remain: drop the container itself.
            val inner = ctx.removals.subList(startIndex, ctx.removals.size)
            val reasons = ArrayList<String>()
            reasons += "only ad leftovers remained"
            inner.forEach { reasons += it.reasons.take(2) }
            val best = inner.maxOfOrNull { it.score } ?: 1.0
            inner.clear()
            record(ctx, path, path.substringAfterLast('.').takeIf { '[' !in it }, obj, Evidence(best, reasons), owner, Removal.Kind.CONTAINER)
            return null
        }
        return if (changed) JsonObject(out) else obj
    }

    private fun cleanArray(arr: JsonArray, path: String, ctx: Ctx, depth: Int, owner: String?): JsonArray {
        val r = ctx.r
        val out = ArrayList<JsonElement>(arr.size)
        var changed = false
        for ((i, el) in arr.withIndex()) {
            val childPath = "$path[$i]"
            when (el) {
                is JsonObject -> {
                    val isContent = ctx.content.containsKey(el)
                    val ev = scoreItem(el, ctx, depth + 1)
                    val threshold = if (isContent) r.t.removeContentItem else r.t.removeMember
                    if (ev.score >= threshold) {
                        record(ctx, childPath, null, el, ev, ctx.content[el] ?: owner, Removal.Kind.ITEM)
                        changed = true
                        continue
                    }
                    val nv = cleanObject(el, childPath, ctx, depth + 1, owner)
                    if (nv == null) {
                        changed = true
                        continue
                    }
                    if (nv !== el) changed = true
                    out += nv
                }
                is JsonPrimitive -> {
                    if (el.isString) {
                        val ev = scoreString(el.content, r)
                        if (ev.score >= r.t.removeMember) {
                            record(ctx, childPath, null, el, ev, owner, Removal.Kind.VALUE)
                            changed = true
                            continue
                        }
                    }
                    out += el
                }
                is JsonArray -> {
                    val nv = cleanArray(el, childPath, ctx, depth + 1, owner)
                    if (nv !== el) changed = true
                    out.add(nv)
                }
            }
        }
        return if (changed) JsonArray(out) else arr
    }

    // ------------------------------------------------------------------ helpers

    private fun harvest(v: JsonElement, owner: String, ctx: Ctx, depth: Int) {
        if (depth > 12) return
        val r = ctx.r
        when (v) {
            is JsonObject -> {
                var start: Double? = null
                var dur: Double? = null
                for ((k, x) in v) {
                    val nk = Tokens.normalizeKey(k)
                    if (nk in r.scheduleTimeKeys && start == null) {
                        numberOf(x)?.let { n -> start = if (nk.endsWith("ms")) n / 1000.0 else n }
                    } else if (nk in r.scheduleDurationKeys && dur == null) {
                        numberOf(x)?.let { n -> dur = if (nk.endsWith("ms")) n / 1000.0 else n }
                    }
                }
                val s = start
                val d = dur
                if (s != null && d != null && d > 0 && s >= 0) ctx.declared += DeclaredAdBreak(owner, s, d)
                for (x in v.values) harvest(x, owner, ctx, depth + 1)
            }
            is JsonArray -> for (x in v) harvest(x, owner, ctx, depth + 1)
            else -> Unit
        }
    }

    private fun collectContent(node: JsonElement, ctx: Ctx, out: MutableList<ContentItem>, depth: Int) {
        if (depth > MAX_DEPTH) return
        val r = ctx.r
        when (node) {
            is JsonObject -> {
                if (isContentLike(node, r)) {
                    val id = contentId(node, r)
                    if (id != null) {
                        val nk = keyIndex(node)
                        val hosts = HashSet<String>()
                        for (a in r.contentMedia + r.contentThumb) {
                            val k = nk[a] ?: continue
                            val v = node[k] as? JsonPrimitive ?: continue
                            if (!v.isString || !scorer.looksLikeUrl(v.content)) continue
                            val url = scorer.parse(v.content) ?: continue
                            if (scorer.score(v.content, considerOrigin = false).score < 0.5) hosts += url.host
                        }
                        out += ContentItem(id, hosts)
                    }
                }
                for (v in node.values) collectContent(v, ctx, out, depth + 1)
            }
            is JsonArray -> for (v in node) collectContent(v, ctx, out, depth + 1)
            else -> Unit
        }
    }

    private fun collectUrls(v: JsonElement, out: MutableList<String>, limit: Int = 30): List<String> {
        if (out.size >= limit) return out
        when (v) {
            is JsonPrimitive -> if (v.isString) {
                val s = v.content
                if (scorer.looksLikeUrl(s)) out += s.trim()
                else if ('<' in s && "http" in s) URL_IN_TEXT.findAll(s).take(limit - out.size).forEach { out += it.value }
            }
            is JsonObject -> for (x in v.values) collectUrls(x, out, limit)
            is JsonArray -> for (x in v) collectUrls(x, out, limit)
        }
        return out
    }

    companion object {
        const val MAX_DEPTH = 64
        private val URL_IN_TEXT = Regex("https?://[^\\s\"'<>\\]]+")
        private val TIMECODE = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{2})(?:\\.(\\d+))?")

        fun numberOf(v: JsonElement): Double? {
            if (v !is JsonPrimitive || v is JsonNull) return null
            if (!v.isString) return if (v.booleanOrNull != null) null else v.content.toDoubleOrNull()
            val s = v.content.trim()
            s.toDoubleOrNull()?.let { return it }
            val m = TIMECODE.matchEntire(s) ?: return null
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val min = m.groupValues[2].toInt()
            val sec = m.groupValues[3].toInt()
            val frac = m.groupValues[4].takeIf { it.isNotEmpty() }?.let { "0.$it".toDouble() } ?: 0.0
            return h * 3600.0 + min * 60 + sec + frac
        }

        fun preview(v: JsonElement, n: Int = 160): String {
            val s = v.toString()
            return if (s.length <= n) s else s.take(n - 1) + "\u2026"
        }
    }
}
