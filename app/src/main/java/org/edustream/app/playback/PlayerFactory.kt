package org.edustream.app.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.OkHttpClient

object PlayerFactory {

    /** The main player. All manifests, segments and captions go through [client] (and therefore the ad blocker). */
    @OptIn(UnstableApi::class)
    fun createMainPlayer(context: Context, client: OkHttpClient): ExoPlayer {
        val sources = DefaultMediaSourceFactory(context).setDataSourceFactory(OkHttpDataSource.Factory(client))
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(sources)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are unplugged
            .setWakeMode(C.WAKE_MODE_NETWORK) // keep streaming with the screen off
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .apply { pauseAtEndOfMediaItems = true } // lets the UI show the "Up next" countdown
    }

    /** A small muted player used only to show frames while scrubbing the seek bar. */
    @OptIn(UnstableApi::class)
    fun createPreviewPlayer(context: Context, client: OkHttpClient): ExoPlayer {
        val sources = DefaultMediaSourceFactory(context).setDataSourceFactory(OkHttpDataSource.Factory(client))
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(sources)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .build()
            .apply {
                volume = 0f
                playWhenReady = false
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setForceLowestBitrate(true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            }
    }
}
