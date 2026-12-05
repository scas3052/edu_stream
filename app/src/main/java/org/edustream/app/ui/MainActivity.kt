package org.edustream.app.ui

import android.Manifest
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.edustream.app.AppGraph
import org.edustream.app.EduStreamApp
import org.edustream.app.playback.PlayerConnection
import org.edustream.app.ui.theme.EduStreamTheme

val LocalMainActivity = staticCompositionLocalOf<MainActivity> { error("MainActivity not provided") }
val LocalGraph = staticCompositionLocalOf<AppGraph> { error("AppGraph not provided") }

class MainActivity : ComponentActivity() {

    lateinit var playerConnection: PlayerConnection
        private set
    private val graph get() = (application as EduStreamApp).graph

    private val _inPip = MutableStateFlow(false)
    val inPip: StateFlow<Boolean> = _inPip.asStateFlow()
    private var pipEligible = false
    private var pipAspect = Rational(16, 9)
    private var videoOnScreen = false
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        requestNotificationPermission()
        playerConnection = PlayerConnection(this).also { it.connect() }
        setContent {
            EduStreamTheme {
                CompositionLocalProvider(LocalMainActivity provides this, LocalGraph provides graph) {
                    AppNavHost(graph)
                }
            }
        }
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** Android 13+ hides the playback notification (and its controls) until this permission is granted. */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Called by the watch screen: may we enter picture-in-picture when the user leaves the app? */
    fun updatePip(eligible: Boolean, aspectRatio: Float?) {
        pipEligible = eligible && graph.settings.pictureInPicture.value
        if (aspectRatio != null && aspectRatio > 0f) {
            val clamped = aspectRatio.coerceIn(1f / 2.39f, 2.39f)
            pipAspect = Rational((clamped * 1000).toInt(), 1000)
        }
        try {
            setPictureInPictureParams(pipParams())
        } catch (_: Exception) {
        }
    }

    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(pipAspect)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(pipEligible)
            b.setSeamlessResizeEnabled(false)
        }
        return b.build()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && pipEligible) {
            try {
                enterPictureInPictureMode(pipParams())
            } catch (_: Exception) {
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        _inPip.value = isInPictureInPictureMode
        if (!isInPictureInPictureMode && lifecycle.currentState == Lifecycle.State.CREATED) {
            // the picture-in-picture window was closed: stop like YouTube does
            playerConnection.player.value?.pause()
        }
        updateVideoTrack()
    }

    /** The watch screen reports whether a video surface is on screen. */
    fun setVideoOnScreen(onScreen: Boolean) {
        videoOnScreen = onScreen
        updateVideoTrack()
    }

    override fun onStart() {
        super.onStart()
        started = true
        updateVideoTrack()
    }

    override fun onStop() {
        super.onStop()
        started = false
        updateVideoTrack()
        if (!isInPictureInPictureMode && !graph.settings.backgroundPlay.value) playerConnection.player.value?.pause()
    }

    override fun onDestroy() {
        playerConnection.release()
        super.onDestroy()
    }

    private fun updateVideoTrack() {
        playerConnection.setVideoEnabled(videoOnScreen && (started || isInPictureInPictureMode))
    }
}
