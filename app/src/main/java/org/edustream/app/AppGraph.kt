package org.edustream.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.edustream.adguard.AdGuard
import org.edustream.app.data.AppSettings
import org.edustream.app.data.HttpClients
import org.edustream.app.data.NetworkMonitor
import org.edustream.app.data.ResumeStore
import org.edustream.app.data.SecureKeyStore
import org.edustream.app.data.VideoApi
import org.edustream.app.data.VideoRepository
import org.edustream.app.data.mock.MockBackend
import org.edustream.app.data.youtube.YouTubeRepository
import org.edustream.app.playback.MediaItemFactory
import org.edustream.app.playback.PlaybackUiPresence
import org.edustream.app.playback.YouTubeWebSession

/** Manual dependency container (one per process). */
class AppGraph(app: Application) {
    val settings = AppSettings(app)
    val secureKeys = SecureKeyStore(app)
    val network = NetworkMonitor(app)
    val adGuard: AdGuard = AdGuard.create(app) // AdGuard
    val mockBackend = MockBackend(app.assets) { network.isOnline.value }
    val http = HttpClients(
        storedKey = { secureKeys.apiKey() },
        config = { settings.effectiveConfig() },
        demoMode = { settings.usingDemo },
        adGuard = adGuard,
        mock = mockBackend,
    )
    val api = VideoApi(http.api, settings, network)
    val repository = VideoRepository(api)
    val resumeStore = ResumeStore(app)
    val youtube = YouTubeRepository(app)
    val mediaItems = MediaItemFactory(repository)
    val uiPresence = PlaybackUiPresence()
    val ytSession = YouTubeWebSession(app)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    init {
        adGuard.setApiBaseUrl(settings.effectiveConfig().baseUrl) // AdGuard: the API server is always trusted
        // AdGuard: when blocking is switched on/off, reload the lesson list so the change shows immediately
        scope.launch { adGuard.enabled.drop(1).collect { repository.clear() } }
    }

    /** Call after demo mode or the API connection changed. */
    fun onConnectionChanged() {
        adGuard.setApiBaseUrl(settings.effectiveConfig().baseUrl)
        repository.clear()
    }
}
