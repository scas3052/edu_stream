package org.edustream.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.UnknownHostException

class VideoApi(
    private val client: OkHttpClient,
    private val settings: AppSettings,
    private val network: NetworkMonitor,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun baseUrl(): HttpUrl? = settings.effectiveConfig().baseUrl.trim().let { if (it.endsWith("/")) it else "$it/" }.toHttpUrlOrNull()

    suspend fun catalog(keyOverride: String? = null): ApiResult<List<Video>> {
        val cfg = settings.effectiveConfig()
        val url = buildUrl(cfg.listPath, null) ?: return ApiResult.Err(ApiError.Network("API address is not set"))
        return when (val r = get(url, keyOverride)) {
            is ApiResult.Err -> r
            is ApiResult.Ok -> {
                val videos = VideoJsonMapper.parseCatalog(r.value, baseUrl())
                ApiResult.Ok(videos)
            }
        }
    }

    suspend fun details(id: String, fallback: Video?): ApiResult<VideoDetails> {
        val cfg = settings.effectiveConfig()
        if (cfg.detailPath.isBlank()) return fallback?.let { ApiResult.Ok(VideoDetails(it, emptyList())) } ?: ApiResult.Err(ApiError.NotFound)
        val url = buildUrl(cfg.detailPath, id) ?: return ApiResult.Err(ApiError.Network("API address is not set"))
        return when (val r = get(url, null)) {
            is ApiResult.Err -> r
            is ApiResult.Ok -> VideoJsonMapper.parseDetails(r.value, baseUrl(), fallback)?.let { ApiResult.Ok(it) } ?: ApiResult.Err(ApiError.Unreadable)
        }
    }

    private fun buildUrl(pathTemplate: String, id: String?): HttpUrl? {
        val base = baseUrl() ?: return null
        val builder = base.newBuilder()
        val pathPart = pathTemplate.substringBefore('?')
        for (segment in pathPart.trim('/').split('/').filter { it.isNotEmpty() }) {
            if (segment == "{id}") builder.addPathSegment(id ?: return null) else builder.addEncodedPathSegment(segment)
        }
        if ('?' in pathTemplate) builder.encodedQuery(pathTemplate.substringAfter('?').replace("{id}", id.orEmpty()))
        return builder.build()
    }

    private suspend fun get(url: HttpUrl, keyOverride: String?): ApiResult<JsonElement> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            if (keyOverride != null) tag(ApiKeyOverride::class.java, ApiKeyOverride(keyOverride))
        }.build()
        try {
            client.newCall(request).execute().use { resp ->
                when {
                    resp.code == 401 -> ApiResult.Err(ApiError.InvalidKey)
                    resp.code == 403 -> ApiResult.Err(ApiError.NoAccess)
                    resp.code == 404 -> ApiResult.Err(ApiError.NotFound)
                    !resp.isSuccessful -> ApiResult.Err(ApiError.Server(resp.code))
                    else -> {
                        val text = resp.body?.string().orEmpty()
                        try {
                            ApiResult.Ok(json.parseToJsonElement(text))
                        } catch (_: Exception) {
                            ApiResult.Err(ApiError.Unreadable)
                        }
                    }
                }
            }
        } catch (e: UnknownHostException) {
            ApiResult.Err(if (!network.isOnline.value) ApiError.Offline else ApiError.Network(e.message))
        } catch (e: IOException) {
            ApiResult.Err(if (!network.isOnline.value) ApiError.Offline else ApiError.Network(e.message))
        }
    }
}
