package org.edustream.adguard

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.edustream.adguard.net.RequestPurpose
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

object TestSupport {
    val rulesJson: String by lazy { File("src/main/assets/adguard/rules.json").readText() }

    fun fixture(name: String): String =
        requireNotNull(TestSupport::class.java.getResource("/fixtures/$name")) { "missing fixture $name" }.readText()

    /** A guard wired to a fake network that serves whatever [serve] registered. */
    class Harness(apiBase: String = "https://api.edustream.mock/v1/") {
        val guard = AdGuard.createForTesting(rulesJson).also { it.setApiBaseUrl(apiBase) }
        val seen = CopyOnWriteArrayList<Request>()
        private val routes = HashMap<String, Triple<Int, String, String>>()
        private val network = Interceptor { chain ->
            val req = chain.request()
            seen += req
            val (code, type, body) = routes[req.url.toString()] ?: Triple(200, "image/gif", "GIF89a")
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body(body.toResponseBody(type.toMediaTypeOrNull())).build()
        }
        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(guard.interceptor).addInterceptor(network).build()

        fun serve(url: String, body: String, type: String = "application/json", code: Int = 200) {
            routes[url] = Triple(code, type, body)
        }

        fun get(url: String, purpose: RequestPurpose): Pair<Int, String> {
            val req = Request.Builder().url(url).tag(RequestPurpose::class.java, purpose).build()
            client.newCall(req).execute().use { return it.code to it.body!!.string() }
        }

        fun reached(url: String) = seen.any { it.url.toString() == url }
    }
}
