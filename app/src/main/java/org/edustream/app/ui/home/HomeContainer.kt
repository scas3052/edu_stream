package org.edustream.app.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import org.edustream.app.ui.LocalGraph
import org.edustream.app.ui.onboarding.KeyEntryScreen
import org.edustream.app.ui.youtube.FullscreenOverlay
import org.edustream.app.ui.youtube.YouTubeBrowser
import org.edustream.app.ui.youtube.YouTubeTab
import org.edustream.app.ui.youtube.rememberFullscreenState

/**
 * The app's front page: a **Lessons** tab (the key entry until a key is saved, then the school's lessons) and a
 * **YouTube** tab (YouTube's own mobile site). Both tabs are available from the first launch.
 */
@Composable
fun HomeContainer(onOpenVideo: (String) -> Unit, onOpenSettings: () -> Unit, onChangeKey: () -> Unit) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(0) }
    var hasKey by remember { mutableStateOf(graph.secureKeys.hasKey()) }
    val fullscreen = rememberFullscreenState()
    val browser = remember { YouTubeBrowser(context, fullscreen) }
    DisposableEffect(browser) { onDispose { browser.destroy() } }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // The bottom bar handles the navigation-bar inset, so the tab content must not pad for it again.
            Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars)) {
                when {
                    tab == 1 -> YouTubeTab(browser)
                    hasKey -> HomeScreen(onOpenVideo = onOpenVideo, onOpenSettings = onOpenSettings, onChangeKey = onChangeKey)
                    else -> KeyEntryScreen(changing = false, onBack = {}, onDone = { hasKey = true })
                }
            }
            if (fullscreen.view == null) {
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == 0, onClick = { tab = 0 },
                        icon = { Icon(Icons.Filled.School, contentDescription = null) }, label = { Text("Lessons") },
                    )
                    NavigationBarItem(
                        selected = tab == 1, onClick = { tab = 1 },
                        icon = { Icon(Icons.Filled.PlayCircle, contentDescription = null) }, label = { Text("YouTube") },
                    )
                }
            }
        }
        FullscreenOverlay(fullscreen)
    }
}
