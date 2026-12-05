package org.edustream.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.edustream.app.BuildConfig
import org.edustream.app.ui.LocalGraph
import org.edustream.app.ui.LocalMainActivity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onChangeKey: () -> Unit, onOpenDeveloper: () -> Unit, onSignedOut: () -> Unit) {
    val graph = LocalGraph.current
    val activity = LocalMainActivity.current
    val context = LocalContext.current
    val s = graph.settings
    val autoplay by s.autoplay.flow.collectAsStateWithLifecycle()
    val captions by s.captionsOn.flow.collectAsStateWithLifecycle()
    val pip by s.pictureInPicture.flow.collectAsStateWithLifecycle()
    val background by s.backgroundPlay.flow.collectAsStateWithLifecycle()
    val partner by s.partnerBackgroundDemo.flow.collectAsStateWithLifecycle()
    val developer by s.developerOptions.flow.collectAsStateWithLifecycle()
    var versionTaps by remember { mutableIntStateOf(0) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
        )
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item { Header("Account") }
            item { Row2("API key", graph.secureKeys.masked() ?: "Not set", onClick = onChangeKey, action = "Change") }
            item {
                Row2("Remove key from this device", "You'll need your key again to watch lessons", onClick = {
                    activity.playerConnection.player.value?.run { stop(); clearMediaItems() }
                    graph.secureKeys.clear()
                    graph.repository.clear()
                    onSignedOut()
                })
            }
            item { Header("Playback") }
            item { SwitchRow("Autoplay", "Play the next lesson after a short countdown", autoplay) { s.autoplay.set(it) } }
            item { SwitchRow("Captions", "Show captions by default when a lesson has them", captions) { s.captionsOn.set(it) } }
            item { SwitchRow("Picture-in-picture", "Keep watching in a small window when you leave the app", pip) { s.pictureInPicture.set(it) } }
            item { SwitchRow("Background play", "Keep the sound playing when the app is in the background or the screen is locked", background) { s.backgroundPlay.set(it) } }
            if (developer) {
                item { Header("Developer") }
                item {
                    SwitchRow(
                        "Partner demo: YouTube background play",
                        "Experimental. Keeps YouTube videos playing in the background with a notification. Use only for the approved YouTube trial.",
                        partner,
                    ) {
                        s.partnerBackgroundDemo.set(it)
                        if (!it) graph.ytSession.shutdown()
                    }
                }
                item { Row2("Developer options", "Ad blocker, demo mode, API connection", onClick = onOpenDeveloper) }
            }
            item { Header("About") }
            item {
                Row2("Version", BuildConfig.VERSION_NAME, onClick = {
                    if (!developer) {
                        versionTaps++
                        if (versionTaps >= 5) {
                            s.developerOptions.set(true)
                            Toast.makeText(context, "Developer options unlocked", Toast.LENGTH_SHORT).show()
                        }
                    }
                })
            }
        }
    }
}

@Composable
internal fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary,
        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 4.dp))
}

@Composable
internal fun Row2(title: String, subtitle: String, onClick: (() -> Unit)? = null, action: String? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) Text(action, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
