package org.edustream.app.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.edustream.adguard.playback.PlaybackAdWatchdog
import org.edustream.app.data.Video
import org.edustream.app.data.VideoRepository

class MediaItemFactory(private val repository: VideoRepository) {

    fun create(video: Video): MediaItem? {
        val url = video.streamUrl ?: return null
        val extras = Bundle().apply {
            // AdGuard: lets the playback safety net compare the stream with the lesson length the API reported.
            putLong(PlaybackAdWatchdog.EXTRA_EXPECTED_DURATION_MS, video.durationMs ?: 0L)
            putString(EXTRA_SHARE_URL, video.shareUrl)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(video.title)
            .setDisplayTitle(video.title)
            .setArtist(video.author ?: video.category)
            .setArtworkUri(video.thumbnailUrl?.let(Uri::parse))
            .setExtras(extras)
            .build()
        val subtitles = video.captions.map { c ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(c.url))
                .setMimeType(c.mimeType)
                .setLanguage(c.language)
                .setLabel(c.label)
                .build()
        }
        return MediaItem.Builder()
            .setMediaId(video.id)
            .setUri(url)
            .apply { video.streamMimeType?.let { setMimeType(it) } }
            .setSubtitleConfigurations(subtitles)
            .setMediaMetadata(metadata)
            .build()
    }

    /** Media items arriving from a controller are rebuilt from the repository (single source of truth). */
    fun resolve(item: MediaItem): MediaItem = repository.video(item.mediaId)?.let { create(it) } ?: item

    companion object {
        const val EXTRA_SHARE_URL = "org.edustream.SHARE_URL"
    }
}
