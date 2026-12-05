package org.edustream.app.ui.player

import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import java.util.Locale

private enum class Page { MAIN, QUALITY, SPEED, CAPTIONS }

private data class Choice(val label: String, val selected: Boolean, val apply: () -> Unit)

private val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/** Quality, playback speed and captions - the YouTube player's gear menu. */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@OptIn(UnstableApi::class)
@Composable
fun PlayerSettingsSheet(
    player: Player,
    ui: PlayerUiState,
    onCaptionsChosen: (enabled: Boolean, language: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var page by remember { mutableStateOf(Page.MAIN) }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val params = player.trackSelectionParameters
    val videoGroups = ui.tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
    val textGroups = ui.tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val qualityOverride = videoGroups.firstNotNullOfOrNull { g -> params.overrides[g.mediaTrackGroup]?.let { g to it } }

    val qualityChoices = buildList {
        add(Choice(if (ui.videoHeight > 0) "Auto (${ui.videoHeight}p)" else "Auto", qualityOverride == null) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
        })
        val seen = HashSet<Int>()
        videoGroups.forEach { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.sortedByDescending { g.getTrackFormat(it).height }.forEach { i ->
                val h = g.getTrackFormat(i).height
                if (h > 0 && seen.add(h)) {
                    val selected = qualityOverride != null && qualityOverride.first == g && qualityOverride.second.trackIndices.contains(i)
                    add(Choice("${h}p", selected) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                    })
                }
            }
        }
    }
    val speedChoices = SPEEDS.map { s ->
        Choice(if (s == 1f) "Normal" else "${s}x".replace(".0x", "x"), Math.abs(ui.speed - s) < 0.01f) { player.setPlaybackSpeed(s) }
    }
    val textSelected: Tracks.Group? = textGroups.firstOrNull { it.isSelected }
    val captionChoices = buildList {
        add(Choice("Off", !ui.textEnabled || textSelected == null) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            onCaptionsChosen(false, null)
        })
        textGroups.forEach { g ->
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val label = f.label ?: f.language?.let { Locale.forLanguageTag(it).displayName } ?: "Captions ${i + 1}"
                add(Choice(label, ui.textEnabled && g.isTrackSelected(i)) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                    onCaptionsChosen(true, f.language)
                })
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
            when (page) {
                Page.MAIN -> {
                    MainRow(Icons.Outlined.HighQuality, "Quality", qualityChoices.firstOrNull { it.selected }?.label ?: "Auto") { page = Page.QUALITY }
                    MainRow(Icons.Outlined.Speed, "Playback speed", speedChoices.firstOrNull { it.selected }?.label ?: "${ui.speed}x") { page = Page.SPEED }
                    MainRow(Icons.Outlined.ClosedCaption, "Captions", captionChoices.firstOrNull { it.selected }?.label ?: "Off") { page = Page.CAPTIONS }
                }
                Page.QUALITY -> ChoiceList("Quality for current video", qualityChoices, { page = Page.MAIN }, onDismiss)
                Page.SPEED -> ChoiceList("Playback speed", speedChoices, { page = Page.MAIN }, onDismiss)
                Page.CAPTIONS -> ChoiceList(if (textGroups.isEmpty()) "No captions for this video" else "Captions", captionChoices, { page = Page.MAIN }, onDismiss)
            }
        }
    }
}

@Composable
private fun MainRow(icon: ImageVector, title: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(20.dp))
        Text(title, modifier = Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChoiceList(title: String, choices: List<Choice>, onBack: () -> Unit, onDone: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onBack).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        Spacer(Modifier.width(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
    choices.forEach { c ->
        Row(
            Modifier.fillMaxWidth().clickable { c.apply(); onDone() }.padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (c.selected) Icon(Icons.Filled.Check, contentDescription = "Selected", modifier = Modifier.size(22.dp)) else Spacer(Modifier.size(22.dp))
            Spacer(Modifier.width(20.dp))
            Text(c.label)
        }
    }
}
