package org.edustream.app.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One double-tap seek gesture: side (-1 back / +1 forward), accumulated seconds, where the finger was. */
data class SeekFeedback(val side: Int, val seconds: Int, val tap: Offset, val time: Long)

private const val AREA = 0.42f

private fun arcShape(left: Boolean) = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    if (left) {
        moveTo(0f, 0f)
        lineTo(w * 0.72f, 0f)
        cubicTo(w * 1.02f, h * 0.25f, w * 1.02f, h * 0.75f, w * 0.72f, h)
        lineTo(0f, h)
    } else {
        moveTo(w, 0f)
        lineTo(w * 0.28f, 0f)
        cubicTo(-w * 0.02f, h * 0.25f, -w * 0.02f, h * 0.75f, w * 0.28f, h)
        lineTo(w, h)
    }
    close()
}

/** The familiar YouTube double-tap feedback: curved shaded side, expanding ripple, moving arrows, "N seconds". */
@Composable
fun DoubleTapSeekOverlay(feedback: SeekFeedback, modifier: Modifier = Modifier) {
    val left = feedback.side < 0
    val shape = remember(left) { arcShape(left) }
    val ripple = remember { Animatable(0f) }
    LaunchedEffect(feedback.time) {
        ripple.snapTo(0f)
        ripple.animateTo(1f, tween(450))
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val parentWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
        Box(
            Modifier.fillMaxHeight().fillMaxWidth(AREA).align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
                .clip(shape).background(Color.White.copy(alpha = 0.12f)),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val localX = if (left) feedback.tap.x else feedback.tap.x - (parentWidthPx - size.width)
                drawCircle(
                    Color.White.copy(alpha = 0.22f * (1f - ripple.value)),
                    radius = size.maxDimension * 0.7f * ripple.value,
                    center = Offset(localX, feedback.tap.y),
                )
            }
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                SeekArrows(left)
                Text("${feedback.seconds} seconds", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun SeekArrows(left: Boolean) {
    val transition = rememberInfiniteTransition(label = "arrows")
    val phase by transition.animateFloat(0f, 3f, infiniteRepeatable(tween(750, easing = LinearEasing), RepeatMode.Restart), label = "phase")
    Row(Modifier.rotate(if (left) 180f else 0f)) {
        for (i in 0 until 3) {
            val distance = ((phase - i + 3f) % 3f)
            val alpha = (1f - distance / 1.5f).coerceIn(0.25f, 1f)
            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp).alpha(alpha))
        }
    }
}
