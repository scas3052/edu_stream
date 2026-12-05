package org.edustream.app.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.edustream.app.ui.youtube.YouTubeHomeTab

/** Home with two tabs: the school's lessons, and a YouTube feed that plays in YouTube's embedded player. */
@Composable
fun HomeContainer(
    onOpenVideo: (String) -> Unit,
    onOpenYouTubeVideo: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onChangeKey: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Scaffold(
        bottomBar = {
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
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            if (tab == 0) {
                HomeScreen(onOpenVideo = onOpenVideo, onOpenSettings = onOpenSettings, onChangeKey = onChangeKey)
            } else {
                YouTubeHomeTab(onOpenVideo = onOpenYouTubeVideo, onOpenSettings = onOpenSettings)
            }
        }
    }
}
