package org.edustream.app.data.mock

import android.content.res.AssetManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.edustream.app.data.ApiConfig
import java.io.IOException
import java.net.UnknownHostException

/**
 * Demo mode: a fake version of the school's video API, built into the app.
 *
 * It behaves like the real (badly built) backend: API keys decide which subject a student sees, responses carry ads
 * in many shapes, and the video streams contain ad segments. Every request that reaches one of the fake ad /
 * tracking servers is logged in [adRequestsReceived] - with ad blocking ON that log stays empty.
 */
class MockBackend(private val assets: AssetManager, private val online: () -> Boolean) {

    data class Hit(val timeMs: Long, val url: String)
    data class DemoKey(val key: String, val description: String)

    private val _adHits = MutableStateFlow<List<Hit>>(emptyList())
    val adRequestsReceived: StateFlow<List<Hit>> = _adHits.asStateFlow()

    fun clearLog() {
        _adHits.value = emptyList()
    }

    fun serve(request: Request): Response {
        if (!online()) throw UnknownHostException("No internet connection")
        return if (request.url.host == API_HOST) serveApi(request) else serveStatic(request)
    }

    private fun serveApi(request: Request): Response {
        sleep(250)
        val key = (request.header("X-API-Key") ?: request.url.queryParameter("api_key")
            ?: request.header("Authorization")?.removePrefix("Bearer "))?.trim()?.uppercase()
        val subject = when (key) {
            "SCIENCE-DEMO-KEY" -> "science"
            "MATH-DEMO-KEY" -> "math"
            "CLEAN-DEMO-KEY" -> "clean"
            "NOACCESS-DEMO-KEY" -> return json(request, 403, """{"error":"no_access","message":"This key has no subjects assigned."}""")
            else -> return json(request, 401, """{"error":"invalid_api_key","message":"The API key is not valid."}""")
        }
        val segments = request.url.pathSegments.filter { it.isNotEmpty() }
        return when {
            segments == listOf("v1", "videos") -> asset(request, "mock/api/$subject/videos.json", "application/json")
            segments.size == 3 && segments[0] == "v1" && segments[1] == "videos" -> {
                val id = segments[2]
                when {
                    id in ALLOWED.getValue(subject) -> asset(request, "mock/api/$subject/video_$id.json", "application/json")
                    ALLOWED.values.any { id in it } ->
                        json(request, 403, """{"error":"forbidden","message":"This key does not include this lesson."}""")
                    else -> json(request, 404, """{"error":"not_found"}""")
                }
            }
            else -> json(request, 404, """{"error":"not_found"}""")
        }
    }

    private fun serveStatic(request: Request): Response {
        val host = request.url.host
        val path = request.url.encodedPath
        val isAdServer = host != MEDIA_HOST && host != API_HOST
        if (isAdServer) _adHits.update { (listOf(Hit(System.currentTimeMillis(), request.url.toString())) + it).take(200) }
        sleep(if (path.endsWith(".ts")) 30 else 60)
        val bytes = read("mock/hosts/$host$path")
        if (bytes == null) {
            return if (isAdServer) respond(request, 200, PIXEL_GIF, "image/gif") else respond(request, 404, ByteArray(0), "text/plain")
        }
        return respond(request, 200, bytes, contentType(path))
    }

    private fun asset(request: Request, path: String, type: String): Response =
        read(path)?.let { respond(request, 200, it, type) } ?: json(request, 404, """{"error":"not_found"}""")

    private fun json(request: Request, code: Int, body: String) = respond(request, code, body.toByteArray(), "application/json")

    private fun respond(request: Request, code: Int, body: ByteArray, type: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .header("Content-Type", type)
            .body(body.toResponseBody(type.toMediaTypeOrNull()))
            .build()

    private fun read(path: String): ByteArray? = try {
        assets.open(path).use { it.readBytes() }
    } catch (_: IOException) {
        null
    }

    private fun contentType(path: String): String = when {
        path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
        path.endsWith(".ts") -> "video/mp2t"
        path.endsWith(".vtt") -> "text/vtt"
        path.endsWith(".jpg") -> "image/jpeg"
        path.endsWith(".png") -> "image/png"
        path.endsWith(".gif") -> "image/gif"
        path.endsWith(".json") -> "application/json"
        path.endsWith(".mpd") -> "application/dash+xml"
        path.endsWith(".mp4") -> "video/mp4"
        path.endsWith("/vast") || path.endsWith("/vmap") || path.endsWith(".xml") -> "application/xml"
        else -> "application/octet-stream"
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    companion object {
        const val API_HOST = "api.edustream.mock"
        const val MEDIA_HOST = "media.edustream.mock"

        val DEMO_CONFIG = ApiConfig(
            baseUrl = "https://$API_HOST/v1/", listPath = "videos", detailPath = "videos/{id}",
            keyHeader = "X-API-Key", keyPrefix = "", keyQueryParam = "", sendKeyToMediaHosts = false, shareTimeParam = "t",
        )

        val DEMO_KEYS = listOf(
            DemoKey("SCIENCE-DEMO-KEY", "Science lessons; the backend adds ads in every form"),
            DemoKey("MATH-DEMO-KEY", "Math lessons; ads hidden under obfuscated field names"),
            DemoKey("CLEAN-DEMO-KEY", "Science lessons from an ad-free backend (nothing to remove)"),
            DemoKey("NOACCESS-DEMO-KEY", "A key with no subjects (shows the 'contact your teacher' message)"),
        )

        private val ALLOWED = mapOf(
            "science" to setOf("sci-photosynthesis", "sci-newtons-laws", "sci-states-of-matter", "sci-persuasion"),
            "math" to setOf("math-fractions", "math-pythagoras", "math-linear-equations"),
            "clean" to setOf("sci-photosynthesis", "sci-newtons-laws", "sci-states-of-matter"),
        )

        private val PIXEL_GIF = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00,
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x21, 0xF9.toByte(), 0x04, 0x01, 0x00, 0x00, 0x00, 0x00, 0x2C,
            0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x02, 0x01, 0x44, 0x00, 0x3B,
        )
    }
}

/** Routes requests for *.mock hosts to the built-in demo backend while demo mode is on. Sits last in the chain. */
class MockBackendInterceptor(private val backend: MockBackend, private val enabled: () -> Boolean) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        return if (request.url.host.endsWith(".mock") && enabled()) backend.serve(request) else chain.proceed(request)
    }
}
