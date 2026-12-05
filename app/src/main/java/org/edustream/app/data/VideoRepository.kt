package org.edustream.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class VideoRepository(private val api: VideoApi) {

    sealed interface CatalogState {
        data object Idle : CatalogState
        data object Loading : CatalogState
        data class Ready(val videos: List<Video>, val categories: List<String>, val refreshing: Boolean = false) : CatalogState
        data class Failed(val error: ApiError) : CatalogState
    }

    private val _catalog = MutableStateFlow<CatalogState>(CatalogState.Idle)
    val catalog: StateFlow<CatalogState> = _catalog.asStateFlow()
    private val details = ConcurrentHashMap<String, VideoDetails>()
    private val mutex = Mutex()

    fun videos(): List<Video> = (_catalog.value as? CatalogState.Ready)?.videos.orEmpty()

    fun video(id: String): Video? = details[id]?.video ?: videos().firstOrNull { it.id == id }

    fun cachedDetails(id: String): VideoDetails? = details[id]

    /** Used after a key was validated: the list we already fetched becomes the catalog. */
    fun setCatalog(videos: List<Video>) {
        details.clear()
        _catalog.value = ready(videos)
    }

    suspend fun loadCatalog(force: Boolean = false) = mutex.withLock {
        val current = _catalog.value
        if (!force && current is CatalogState.Ready) return@withLock
        _catalog.value = if (current is CatalogState.Ready) current.copy(refreshing = true) else CatalogState.Loading
        _catalog.value = when (val r = api.catalog()) {
            is ApiResult.Ok -> if (r.value.isEmpty()) CatalogState.Failed(ApiError.NoAccess) else ready(r.value)
            is ApiResult.Err -> if (current is CatalogState.Ready && !r.error.isKeyProblem) current.copy(refreshing = false) else CatalogState.Failed(r.error)
        }
    }

    suspend fun details(id: String): ApiResult<VideoDetails> {
        details[id]?.let { return ApiResult.Ok(it) }
        val fallback = video(id)
        return when (val r = api.details(id, fallback)) {
            is ApiResult.Ok -> {
                // keep only related lessons the student can actually open
                val catalogIds = videos().map { it.id }.toSet()
                val related = if (catalogIds.isEmpty()) r.value.related else r.value.related.filter { it.id in catalogIds }
                val fixed = r.value.copy(related = related)
                details[id] = fixed
                ApiResult.Ok(fixed)
            }
            is ApiResult.Err -> if (fallback != null && r.error !is ApiError.Offline && !r.error.isKeyProblem) {
                ApiResult.Ok(VideoDetails(fallback, emptyList()))
            } else r
        }
    }

    /** Autoplay order: first related lesson not just watched, otherwise the next one in the list. */
    fun nextAfter(id: String, exclude: Set<String> = emptySet()): Video? {
        val catalog = videos()
        val byId = catalog.associateBy { it.id }
        details[id]?.let { d ->
            (d.related.map { it.id } + d.video.relatedIds).distinct()
                .firstOrNull { it != id && it !in exclude && it in byId }
                ?.let { return byId[it] }
        }
        val i = catalog.indexOfFirst { it.id == id }
        if (i < 0) return null
        return catalog.drop(i + 1).firstOrNull { it.id !in exclude } ?: catalog.take(i).firstOrNull { it.id !in exclude && it.id != id }
    }

    fun clear() {
        details.clear()
        _catalog.value = CatalogState.Idle
    }

    private fun ready(videos: List<Video>) =
        CatalogState.Ready(videos, videos.mapNotNull { it.category }.distinct())
}
