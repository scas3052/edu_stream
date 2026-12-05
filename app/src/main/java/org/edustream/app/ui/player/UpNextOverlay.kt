package org.edustream.app.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.edustream.app.data.Video
import kotlin.math.ceil

/** "Up next in 5" countdown shown when a lesson ends with autoplay on. */
@Composable
fun UpNextOverlay(next: Video, seconds: Int = 5, onPlayNow: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val progress = remember(next.id) { Animatable(0f) }
    LaunchedEffect(next.id) {
        progress.animateTo(1f, tween(seconds * 1000, easing = LinearEasing))
        onPlayNow()
    }
    Box(modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(16.dp)) {
            Text("Up next in ${ceil(seconds * (1f - progress.value)).toInt().coerceAtLeast(0)}", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
            Text(next.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 320.dp))
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(64.dp).clip(CircleShape).clickable(onClick = onPlayNow)) {
                CircularProgressIndicator(progress = { progress.value }, modifier = Modifier.size(60.dp), color = Color.White, strokeWidth = 3.dp,
                    trackColor = Color.White.copy(alpha = 0.25f))
                Icon(Icons.Filled.PlayArrow, contentDescription = "Play now", tint = Color.White, modifier = Modifier.size(34.dp))
            }
            Row { TextButton(onClick = onCancel) { Text("CANCEL", color = Color.White) } }
        }
    }
}
