package org.edustream.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.edustream.adguard.AdGuard
import org.edustream.adguard.net.PurposeTagger
import org.edustream.adguard.net.RequestPurpose
import org.edustream.app.data.mock.MockBackend
import org.edustream.app.data.mock.MockBackendInterceptor
import java.util.concurrent.TimeUnit

/** Lets a single request carry a key that is not stored yet (used to validate a key before saving it). */
class ApiKeyOverride(val key: String)

/**
 * Adds the student's key to requests for the API server (and, if configured, media servers). This is the app's
 * normal access control path; the ad blocker sits after it and never reads or changes the key.
 */
class ApiKeyInterceptor(
    private val storedKey: () -> String?,
    private val config: () -> ApiConfig,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val cfg = config()
        val key = request.tag(ApiKeyOverride::class.java)?.key ?: storedKey() ?: return chain.proceed(request)
        val apiHost = cfg.baseUrl.toHttpUrlOrNull()?.host
        val purpose = request.tag(RequestPurpose::class.java)
        val sendHere = request.url.host.equals(apiHost, ignoreCase = true) ||
            (cfg.sendKeyToMediaHosts && purpose != null && purpose != RequestPurpose.OTHER)
        if (!sendHere) return chain.proceed(request)
        val builder = request.newBuilder()
        if (cfg.keyQueryParam.isNotBlank()) {
            builder.url(request.url.newBuilder().setQueryParameter(cfg.keyQueryParam, key).build())
        } else {
            builder.header(cfg.keyHeader.ifBlank { "X-API-Key" }, cfg.keyPrefix + key)
        }
        return chain.proceed(builder.build())
    }
}

/** One connection pool, several clients tagged with what they are for (API, images, player, seek preview). */
class HttpClients(
    storedKey: () -> String?,
    config: () -> ApiConfig,
    demoMode: () -> Boolean,
    adGuard: AdGuard,
    mock: MockBackend,
) {
    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(ApiKeyInterceptor(storedKey, config))
        .addInterceptor(adGuard.interceptor) // AdGuard: the ad blocker (layers 1-3). Remove this line to disable it.
        .addInterceptor(MockBackendInterceptor(mock, demoMode))
        .build()

    val api: OkHttpClient = tagged(RequestPurpose.API)
    val images: OkHttpClient = tagged(RequestPurpose.IMAGE)
    val player: OkHttpClient = tagged(RequestPurpose.PLAYER)
    val preview: OkHttpClient = tagged(RequestPurpose.PLAYER_PREVIEW)
    val other: OkHttpClient = tagged(RequestPurpose.OTHER)

    private fun tagged(purpose: RequestPurpose): OkHttpClient =
        base.newBuilder().apply { interceptors().add(0, PurposeTagger(purpose)) }.build()
}
