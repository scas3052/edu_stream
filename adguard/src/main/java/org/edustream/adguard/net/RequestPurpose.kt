package org.edustream.adguard.net

import okhttp3.Interceptor
import okhttp3.Response

/** Why the app makes a request. The ad blocker never blocks [API] or [RULES_UPDATE] requests. */
enum class RequestPurpose { API, IMAGE, PLAYER, PLAYER_PREVIEW, RULES_UPDATE, OTHER }

/** Tags every request of an OkHttpClient with a purpose (add it as the first interceptor). */
class PurposeTagger(private val purpose: RequestPurpose) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(RequestPurpose::class.java) != null) return chain.proceed(request)
        return chain.proceed(request.newBuilder().tag(RequestPurpose::class.java, purpose).build())
    }
}
