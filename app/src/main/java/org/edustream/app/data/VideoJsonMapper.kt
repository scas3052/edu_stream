package org.edustream.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.HttpUrl

/**
 * Reads videos out of whatever JSON the API returns. Field names are matched against common aliases
 * (id / videoId / vid, title / name, thumbnail / img / poster, hls / streamUrl / sources[...], duration in seconds,
 * "mm:ss" or ISO-8601, ...), so most APIs work without code changes. Add aliases below if yours differs.
 */
object VideoJsonMapper {
    private val ID = listOf("id", "videoid", "vid", "uuid", "guid", "slug", "contentid", "lessonid", "mediaid")
    private val TITLE = listOf("title", "name", "videotitle", "headline", "lessontitle", "label")
    private val DESCRIPTION = listOf("description", "desc", "summary", "details", "about", "synopsis", "overview")
    private val THUMB = listOf("thumbnail", "thumbnailurl", "thumb", "thumburl", "image", "imageurl", "img", "poster", "posterurl",
        "cover", "coverimage", "thumbnails", "images", "artwork", "preview", "previewimage", "picture")
    private val DURATION = listOf("durationseconds", "durationsec", "durationsecs", "duration", "lengthseconds", "length", "runtime",
        "len", "durationms", "durationmillis", "seconds")
    private val STREAM = listOf("streamurl", "stream", "hls", "hlsurl", "manifesturl", "manifest", "dash", "dashurl", "playbackurl",
        "videourl", "mediaurl", "video", "media", "sources", "source", "src", "mp4", "mp4url", "file", "playback", "url")
    private val SHARE = listOf("sourceurl", "shareurl", "share", "originalurl", "weburl", "permalink", "pageurl", "watchurl",
        "canonicalurl", "publicurl", "link", "url")
    private val CATEGORY = listOf("category", "topic", "subject", "genre", "course", "unit", "section", "categoryname", "tags")
    private val AUTHOR = listOf("teacher", "author", "instructor", "creator", "presenter", "channel", "owner", "uploadedby")
    private val PUBLISHED = listOf("publishedat", "published", "date", "createdat", "uploaddate", "releasedate")
    private val CAPTIONS = listOf("captions", "subtitles", "subs", "tracks", "texttracks", "cc", "closedcaptions")
    private val RELATED = listOf("related", "relatedvideos", "recommendations", "similar", "upnext", "suggested", "more", "next")
    private val CONTAINERS = listOf("videos", "items", "results", "data", "content", "entries", "list", "lessons", "records")
    private val DETAIL_WRAPPERS = listOf("video", "data", "item", "result", "lesson", "content", "record")
    private val PLAYBACK_SIBLINGS = listOf("playback", "stream", "media", "player", "sources")
    private val MEDIA_EXT = Regex("\\.(m3u8|mpd|mp4|m4v|webm|mov|ts)(\\?|$)", RegexOption.IGNORE_CASE)

    fun parseCatalog(root: JsonElement, base: HttpUrl?): List<Video> {
        if (root is JsonObject && isVideoLike(root)) return listOfNotNull(toVideo(root, base))
        val array = bestVideoArray(root) ?: return emptyList()
        return array.mapNotNull { (it as? JsonObject)?.takeIf(::isVideoLike)?.let { o -> toVideo(o, base) } }.distinctBy { it.id }
    }

    fun parseDetails(root: JsonElement, base: HttpUrl?, fallback: Video?): VideoDetails? {
        val main = mainObject(root, fallback?.id)
        val parsed = main?.let { toVideo(it, base) }
        var video = merge(parsed, fallback) ?: return null
        // stream / captions that the API puts next to the video ("playback": {...}) rather than inside it
        val holders = listOfNotNull(root as? JsonObject, main)
        for (holder in holders) {
            val f = fields(holder)
            for (alias in PLAYBACK_SIBLINGS) {
                val sib = f[alias] ?: continue
                if (sib === main) continue
                if (video.streamUrl == null || main == null) streamOf(mapOf(alias to sib), base)?.let { (u, m) -> video = video.copy(streamUrl = u, streamMimeType = m) }
                if (sib is JsonObject) {
                    val caps = captionsOf(fields(sib), base)
                    if (caps.isNotEmpty() && video.captions.isEmpty()) video = video.copy(captions = caps)
                    if (video.streamUrl == null) streamOf(fields(sib), base)?.let { (u, m) -> video = video.copy(streamUrl = u, streamMimeType = m) }
                }
            }
        }
        val related = ArrayList<Video>()
        val relatedIds = ArrayList<String>()
        for (holder in listOfNotNull(main, root as? JsonObject, (root as? JsonObject)?.let { r -> fields(r)["data"] as? JsonObject })) {
            val f = fields(holder)
            for (alias in RELATED) {
                val arr = f[alias] as? JsonArray ?: continue
                for (el in arr) {
                    when {
                        el is JsonObject && isVideoLike(el) -> toVideo(el, base)?.let { if (it.id != video.id) related += it }
                        el is JsonPrimitive && el.isString -> relatedIds += el.content
                    }
                }
            }
        }
        video = video.copy(relatedIds = (video.relatedIds + related.map { it.id } + relatedIds).distinct().filter { it != video.id })
        return VideoDetails(video, related.distinctBy { it.id })
    }

    // ------------------------------------------------------------------

    private fun norm(k: String) = buildString { for (c in k) if (c.isLetterOrDigit()) append(c.lowercaseChar()) }

    private fun fields(o: JsonObject): Map<String, JsonElement> {
        val m = LinkedHashMap<String, JsonElement>()
        for ((k, v) in o) m.putIfAbsent(norm(k), v)
        return m
    }

    private fun str(e: JsonElement?): String? = when (e) {
        null, is JsonNull -> null
        is JsonPrimitive -> e.content.takeIf { it.isNotBlank() && e.booleanOrNull == null || e.isString && it.isNotBlank() }
        else -> null
    }

    private fun first(f: Map<String, JsonElement>, aliases: List<String>): JsonElement? = aliases.firstNotNullOfOrNull { f[it] }

    private fun isUrl(s: String) = s.startsWith("http://") || s.startsWith("https://") || s.startsWith("//") || s.startsWith("/")

    private fun resolve(s: String, base: HttpUrl?): String? {
        val t = s.trim()
        if (t.startsWith("http://") || t.startsWith("https://")) return t
        if (t.startsWith("//")) return "https:$t"
        return base?.resolve(t)?.toString()
    }

    private fun isVideoLike(o: JsonObject): Boolean {
        val f = fields(o)
        val id = first(f, ID)
        if (id !is JsonPrimitive || id is JsonNull || id.content.isBlank()) return false
        if (TITLE.none { (f[it] as? JsonPrimitive)?.let { p -> p.isString && p.content.isNotBlank() } == true }) return false
        val hasStream = STREAM.any { a -> f[a]?.let { v -> v is JsonObject || v is JsonArray || (v is JsonPrimitive && v.isString && isUrl(v.content)) } == true }
        return hasStream || DURATION.any { it in f } || THUMB.any { it in f }
    }

    private fun bestVideoArray(root: JsonElement): JsonArray? {
        var best: JsonArray? = null
        var bestScore = 0.0
        fun visit(e: JsonElement, key: String?, depth: Int) {
            if (depth > 5) return
            when (e) {
                is JsonArray -> {
                    val count = e.count { it is JsonObject && isVideoLike(it) }
                    if (count > 0) {
                        val score = count + (if (key != null && key in CONTAINERS) 0.5 else 0.0) + (if (key != null && key in RELATED) -0.6 else 0.0)
                        if (score > bestScore) {
                            best = e; bestScore = score
                        }
                    }
                    e.forEach { visit(it, null, depth + 1) }
                }
                is JsonObject -> for ((k, v) in e) visit(v, norm(k), depth + 1)
                else -> Unit
            }
        }
        visit(root, null, 0)
        return best
    }

    private fun mainObject(root: JsonElement, preferredId: String?): JsonObject? {
        val o = root as? JsonObject ?: return null
        if (isVideoLike(o)) return o
        val f = fields(o)
        for (w in DETAIL_WRAPPERS) {
            val inner = f[w] as? JsonObject ?: continue
            if (isVideoLike(inner)) return inner
            val f2 = fields(inner)
            for (w2 in DETAIL_WRAPPERS) (f2[w2] as? JsonObject)?.takeIf(::isVideoLike)?.let { return it }
        }
        // search the tree, preferring the requested id and skipping related lists
        var firstFound: JsonObject? = null
        fun visit(e: JsonElement, key: String?, depth: Int): JsonObject? {
            if (depth > 6 || (key != null && key in RELATED)) return null
            when (e) {
                is JsonObject -> {
                    if (isVideoLike(e)) {
                        val id = str(first(fields(e), ID))
                        if (preferredId == null || id == preferredId) return e
                        if (firstFound == null) firstFound = e
                    }
                    for ((k, v) in e) visit(v, norm(k), depth + 1)?.let { return it }
                }
                is JsonArray -> for (x in e) visit(x, null, depth + 1)?.let { return it }
                else -> Unit
            }
            return null
        }
        return visit(o, null, 0) ?: firstFound
    }

    private fun merge(a: Video?, b: Video?): Video? {
        if (a == null) return b
        if (b == null) return a
        return a.copy(
            description = a.description.ifBlank { b.description },
            category = a.category ?: b.category,
            durationMs = a.durationMs ?: b.durationMs,
            thumbnailUrl = a.thumbnailUrl ?: b.thumbnailUrl,
            streamUrl = a.streamUrl ?: b.streamUrl,
            streamMimeType = if (a.streamUrl != null) a.streamMimeType else b.streamMimeType,
            shareUrl = a.shareUrl ?: b.shareUrl,
            author = a.author ?: b.author,
            publishedAt = a.publishedAt ?: b.publishedAt,
            captions = a.captions.ifEmpty { b.captions },
        )
    }

    private fun toVideo(o: JsonObject, base: HttpUrl?): Video? {
        val f = fields(o)
        val id = str(first(f, ID)) ?: return null
        val title = TITLE.firstNotNullOfOrNull { (f[it] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotBlank() } } ?: return null
        val stream = streamOf(f, base)
        return Video(
            id = id,
            title = title.trim(),
            description = DESCRIPTION.firstNotNullOfOrNull { (f[it] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: "",
            category = categoryOf(f),
            durationMs = DURATION.firstNotNullOfOrNull { a -> f[a]?.let { durationOf(a, it) } },
            thumbnailUrl = THUMB.firstNotNullOfOrNull { a -> f[a]?.let { imageOf(it, base) } },
            streamUrl = stream?.first,
            streamMimeType = stream?.second,
            shareUrl = SHARE.firstNotNullOfOrNull { a ->
                str(f[a])?.takeIf { isUrl(it) && !MEDIA_EXT.containsMatchIn(it) }?.let { resolve(it, base) }
            }?.takeIf { it != stream?.first },
            author = AUTHOR.firstNotNullOfOrNull { a -> nameOf(f[a]) },
            publishedAt = PUBLISHED.firstNotNullOfOrNull { a -> str(f[a]) },
            captions = captionsOf(f, base),
            relatedIds = emptyList(),
        )
    }

    private fun nameOf(e: JsonElement?): String? = when (e) {
        is JsonObject -> fields(e).let { str(it["name"]) ?: str(it["displayname"]) ?: str(it["title"]) }
        is JsonArray -> e.firstNotNullOfOrNull { nameOf(it) }
        else -> str(e)
    }

    private fun categoryOf(f: Map<String, JsonElement>): String? =
        CATEGORY.firstNotNullOfOrNull { a -> nameOf(f[a]) }?.trim()?.takeIf { it.isNotEmpty() && it.length < 60 }

    private fun durationOf(alias: String, e: JsonElement): Long? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull || p.booleanOrNull != null && !p.isString) return null
        val s = p.content.trim()
        val ms = alias.endsWith("ms") || alias.endsWith("millis")
        s.toDoubleOrNull()?.let { n ->
            if (n <= 0) return null
            return if (ms || n > 36_000) n.toLong() else (n * 1000).toLong()
        }
        Regex("^P(?:T)?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+(?:\\.\\d+)?)S)?$").matchEntire(s.uppercase())?.let { m ->
            val h = m.groupValues[1].toLongOrNull() ?: 0
            val min = m.groupValues[2].toLongOrNull() ?: 0
            val sec = m.groupValues[3].toDoubleOrNull() ?: 0.0
            return ((h * 3600 + min * 60) * 1000 + (sec * 1000).toLong()).takeIf { it > 0 }
        }
        val parts = s.split(':').map { it.toDoubleOrNull() ?: return null }
        if (parts.size in 2..3) {
            val sec = parts.fold(0.0) { acc, x -> acc * 60 + x }
            return (sec * 1000).toLong().takeIf { it > 0 }
        }
        return null
    }

    private fun imageOf(e: JsonElement, base: HttpUrl?): String? = when (e) {
        is JsonPrimitive -> str(e)?.takeIf { isUrl(it) }?.let { resolve(it, base) }
        is JsonObject -> {
            val f = fields(e)
            listOf("url", "src", "href", "maxres", "high", "large", "medium", "standard", "default", "small")
                .firstNotNullOfOrNull { k -> f[k]?.let { imageOf(it, base) } }
        }
        is JsonArray -> e.filterIsInstance<JsonObject>()
            .maxByOrNull { (fields(it)["width"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0 }
            ?.let { imageOf(it, base) } ?: e.firstNotNullOfOrNull { imageOf(it, base) }
    }

    private fun mimeFor(url: String, typeHint: String?): String? {
        val hint = typeHint?.lowercase().orEmpty()
        return when {
            ".m3u8" in url.lowercase() || "mpegurl" in hint || hint == "hls" -> "application/x-mpegURL"
            ".mpd" in url.lowercase() || "dash" in hint -> "application/dash+xml"
            else -> null
        }
    }

    /** (url, mimeType) of the best playable source. */
    private fun streamOf(f: Map<String, JsonElement>, base: HttpUrl?): Pair<String, String?>? {
        for (alias in STREAM) {
            val v = f[alias] ?: continue
            when (v) {
                is JsonPrimitive -> {
                    val s = str(v) ?: continue
                    if (!isUrl(s)) continue
                    if ((alias == "url" || alias == "source" || alias == "link") && !MEDIA_EXT.containsMatchIn(s)) continue
                    val u = resolve(s, base) ?: continue
                    return u to mimeFor(u, if (alias.startsWith("hls")) "hls" else if (alias.startsWith("dash")) "dash" else null)
                }
                is JsonObject -> {
                    val inner = fields(v)
                    for (k in listOf("hls", "hlsurl", "dash", "dashurl", "manifest", "url", "src", "file", "mp4", "high", "hd", "sd", "default")) {
                        val s = str(inner[k])?.takeIf { isUrl(it) } ?: continue
                        val u = resolve(s, base) ?: continue
                        return u to mimeFor(u, if (k.startsWith("hls")) "hls" else if (k.startsWith("dash")) "dash" else str(inner["type"]))
                    }
                }
                is JsonArray -> {
                    val candidates = v.mapNotNull { el ->
                        when (el) {
                            is JsonObject -> {
                                val sf = fields(el)
                                val s = (str(sf["url"]) ?: str(sf["src"]) ?: str(sf["file"]) ?: str(sf["href"]))?.takeIf { isUrl(it) }
                                s?.let { resolve(it, base) }?.let { u -> u to mimeFor(u, str(sf["type"]) ?: str(sf["format"])) }
                            }
                            is JsonPrimitive -> str(el)?.takeIf { isUrl(it) }?.let { resolve(it, base) }?.let { u -> u to mimeFor(u, null) }
                            else -> null
                        }
                    }
                    val best = candidates.minByOrNull { (u, m) ->
                        when {
                            m == "application/x-mpegURL" -> 0
                            m == "application/dash+xml" -> 1
                            u.lowercase().contains(".mp4") -> 2
                            else -> 3
                        }
                    }
                    if (best != null) return best
                }
            }
        }
        return null
    }

    private fun captionsOf(f: Map<String, JsonElement>, base: HttpUrl?): List<Caption> {
        val out = ArrayList<Caption>()
        for (alias in CAPTIONS) {
            when (val v = f[alias]) {
                is JsonArray -> for (el in v) {
                    val o = el as? JsonObject ?: continue
                    val cf = fields(o)
                    val url = (str(cf["url"]) ?: str(cf["src"]) ?: str(cf["file"]) ?: str(cf["href"]))?.let { resolve(it, base) } ?: continue
                    val lang = str(cf["lang"]) ?: str(cf["language"]) ?: str(cf["srclang"]) ?: str(cf["code"]) ?: str(cf["locale"]) ?: "und"
                    val label = str(cf["label"]) ?: str(cf["name"]) ?: str(cf["title"]) ?: lang
                    val kind = str(cf["kind"]).orEmpty()
                    if (kind.isNotEmpty() && kind !in listOf("captions", "subtitles")) continue
                    out += Caption(lang, label, url, if (url.lowercase().contains(".srt")) "application/x-subrip" else "text/vtt")
                }
                is JsonObject -> for ((lang, u) in v) {
                    val url = str(u)?.let { resolve(it, base) } ?: continue
                    out += Caption(lang, lang, url)
                }
                else -> Unit
            }
            if (out.isNotEmpty()) break
        }
        return out.distinctBy { it.url }
    }
}
