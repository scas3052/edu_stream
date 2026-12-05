package org.edustream.adguard.net

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.edustream.adguard.AdGuard

/**
 * The guard between the network and the app. Add it with OkHttpClient.Builder.addInterceptor (an *application*
 * interceptor, after any interceptor that adds the API key). It:
 *  - stops ad / tracking requests (layer 2) with a harmless empty answer,
 *  - cleans API responses (layer 1) and stream manifests (layer 3) before the app or the player sees them,
 *  - never touches error responses (401/403/...), request headers or the API key,
 *  - fails safe: on any error the original response is passed through untouched.
 */
class AdGuardInterceptor(private val guard: AdGuard) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!guard.isEnabled) return chain.proceed(request)
        val purpose = request.tag(RequestPurpose::class.java) ?: RequestPurpose.OTHER

        val decision = guard.safely("request check", null) { guard.requestFilter.decide(request.url, purpose) }
        if (decision is RequestFilter.Decision.Block) {
            guard.onRequestBlocked(request, purpose, decision)
            return blockedResponse(request, decision.kind)
        }

        val response = chain.proceed(request)
        return processResponse(request, response, purpose)
    }

    private fun processResponse(request: Request, response: Response, purpose: RequestPurpose): Response {
        if (!response.isSuccessful || response.code == 204) return response
        val body = response.body ?: return response
        val contentType = (body.contentType()?.toString() ?: response.header("Content-Type") ?: "").lowercase()
        val path = request.url.encodedPath.lowercase()
        var kind = guessKind(contentType, path, purpose)
        if (kind == BodyKind.SKIP) return response
        val declared = body.contentLength()
        if (declared > MAX_BYTES) return response
        val bytes = try {
            response.peekBody(MAX_BYTES + 1L).bytes()
        } catch (e: Exception) {
            return response
        }
        if (bytes.size > MAX_BYTES) return response
        if (kind == BodyKind.SNIFF) kind = sniff(bytes)
        if (kind == BodyKind.SKIP) return response
        val cleaned = guard.safely("clean ${kind.name.lowercase()} response", null) {
            guard.cleanBody(kind, bytes, request, purpose)
        } ?: return response
        body.close()
        return response.newBuilder()
            .body(cleaned.toResponseBody(body.contentType()))
            .header("Content-Length", cleaned.size.toString())
            .header("X-AdGuard", "cleaned")
            .build()
    }

    private fun guessKind(contentType: String, path: String, purpose: RequestPurpose): BodyKind = when {
        "mpegurl" in contentType || path.endsWith(".m3u8") || path.endsWith(".m3u") -> BodyKind.HLS
        "dash+xml" in contentType || path.endsWith(".mpd") -> BodyKind.DASH
        "json" in contentType -> BodyKind.JSON
        BINARY_TYPES.any { contentType.startsWith(it) } -> BodyKind.SKIP
        BINARY_EXT.any { path.endsWith(it) } -> BodyKind.SKIP
        "xml" in contentType -> BodyKind.XML
        contentType.isEmpty() || contentType.startsWith("text/plain") || contentType.startsWith("application/octet-stream") ||
            contentType.startsWith("binary/") -> if (purpose == RequestPurpose.IMAGE) BodyKind.SKIP else BodyKind.SNIFF
        else -> BodyKind.SKIP
    }

    private fun sniff(bytes: ByteArray): BodyKind {
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return when {
            head.startsWith("{") || head.startsWith("[") -> BodyKind.JSON
            head.startsWith("#EXTM3U") -> BodyKind.HLS
            head.startsWith("<") && "<MPD" in head -> BodyKind.DASH
            head.startsWith("<") -> BodyKind.XML
            else -> BodyKind.SKIP
        }
    }

    private fun blockedResponse(request: Request, kind: RequestFilter.BlockKind): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .header("X-AdGuard", "blocked")
        return if (kind == RequestFilter.BlockKind.AD_MARKUP) {
            builder.code(200).message("OK (no ads)")
                .body(EMPTY_VAST.toResponseBody("application/xml".toMediaTypeOrNull()))
                .build()
        } else {
            builder.code(204).message("No Content (blocked)")
                .body(ByteArray(0).toResponseBody(null))
                .build()
        }
    }

    enum class BodyKind { JSON, HLS, DASH, XML, SNIFF, SKIP }

    companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
        const val EMPTY_VAST = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><VAST version=\"4.2\"/>"
        private val BINARY_TYPES = listOf("video/", "audio/", "image/", "font/", "application/mp4", "application/vnd.ms-sstr")
        private val BINARY_EXT = listOf(".ts", ".m4s", ".mp4", ".m4a", ".m4v", ".aac", ".mp3", ".webm", ".jpg", ".jpeg", ".png",
            ".gif", ".webp", ".vtt", ".srt", ".key", ".cmfv", ".cmfa")
    }
}
