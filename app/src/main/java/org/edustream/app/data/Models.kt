package org.edustream.app.data

data class Caption(val language: String, val label: String, val url: String, val mimeType: String = "text/vtt")

data class Video(
    val id: String,
    val title: String,
    val description: String = "",
    val category: String? = null,
    val durationMs: Long? = null,
    val thumbnailUrl: String? = null,
    val streamUrl: String? = null,
    val streamMimeType: String? = null,
    val shareUrl: String? = null,
    val author: String? = null,
    val publishedAt: String? = null,
    val captions: List<Caption> = emptyList(),
    val relatedIds: List<String> = emptyList(),
)

data class VideoDetails(val video: Video, val related: List<Video>)

sealed interface ApiError {
    data object InvalidKey : ApiError
    data object NoAccess : ApiError
    data object NotFound : ApiError
    data object Offline : ApiError
    data object Unreadable : ApiError
    data class Server(val code: Int) : ApiError
    data class Network(val message: String?) : ApiError
}

sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>
    data class Err(val error: ApiError) : ApiResult<Nothing>
}

/** Friendly wording for students. */
fun ApiError.title(): String = when (this) {
    ApiError.InvalidKey -> "This key isn't valid"
    ApiError.NoAccess -> "This key doesn't have access"
    ApiError.NotFound -> "Video not found"
    ApiError.Offline -> "You're offline"
    ApiError.Unreadable -> "Couldn't read the video list"
    is ApiError.Server -> "Something went wrong"
    is ApiError.Network -> "Can't reach the server"
}

fun ApiError.message(): String = when (this) {
    ApiError.InvalidKey -> "Check that you typed it exactly as given, or contact your teacher for a new key."
    ApiError.NoAccess -> "Your key has no videos assigned to it yet. Please contact your teacher."
    ApiError.NotFound -> "This video may have been removed, or your key may not include it. Contact your teacher if you need it."
    ApiError.Offline -> "Check your internet connection. We'll try again as soon as you're back online."
    ApiError.Unreadable -> "The server answered in an unexpected format. If this keeps happening, tell your teacher."
    is ApiError.Server -> "The video server had a problem (error $code). Please try again in a moment."
    is ApiError.Network -> "Please check your connection and try again."
}

val ApiError.isKeyProblem: Boolean get() = this == ApiError.InvalidKey || this == ApiError.NoAccess
