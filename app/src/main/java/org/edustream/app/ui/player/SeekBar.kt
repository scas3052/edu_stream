package org.edustream.app.ui.player

import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.changedToUp
import coil.compose.AsyncImage
import org.edustream.app.ui.common.formatTime
import org.edustream.app.ui.theme.BrandRed
import kotlin.math.roundToInt

/**
 * YouTube-style seek bar: buffered range, played range, thumb; grows while scrubbing.
 * [interactive] = false draws only the thin progress line (portrait player with hidden controls).
 */
@Composable
fun PlayerSeekBar(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    interactive: Boolean,
    scrubbing: Boolean,
    onScrubStart: (Long) -> Unit,
    onScrub: (Long) -> Unit,
    onScrubEnd: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val touch = if (interactive && durationMs > 0) Modifier.pointerInput(durationMs) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val w = size.width.toFloat().coerceAtLeast(1f)
            fun at(x: Float) = ((x / w).coerceIn(0f, 1f) * durationMs).toLong()
            var current = at(down.position.x)
            onScrubStart(current)
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUp()) {
                    change.consume()
                    break
                }
                current = at(change.position.x)
                onScrub(current)
                change.consume()
            }
            onScrubEnd(current)
        }
    } else Modifier

    Canvas(modifier.fillMaxWidth().height(if (interactive) 28.dp else 3.dp).then(touch)) {
        val y = if (interactive) size.height / 2 else size.height - 1.5.dp.toPx()
        val stroke = (if (scrubbing) 5.dp else 3.dp).toPx()
        val total = durationMs.coerceAtLeast(1).toFloat()
        val played = (positionMs / total).coerceIn(0f, 1f) * size.width
        val buffered = (bufferedMs / total).coerceIn(0f, 1f) * size.width
        drawLine(Color.White.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), stroke, StrokeCap.Butt)
        drawLine(Color.White.copy(alpha = 0.55f), Offset(0f, y), Offset(buffered, y), stroke, StrokeCap.Butt)
        drawLine(BrandRed, Offset(0f, y), Offset(played, y), stroke, StrokeCap.Butt)
        if (interactive) drawCircle(BrandRed, radius = (if (scrubbing) 9.dp else 6.dp).toPx(), center = Offset(played, y))
    }
}

/**
 * Preview bubble shown above the finger while scrubbing: a real frame (seek-preview player) when available,
 * otherwise the lesson thumbnail, plus the target time.
 */
@Composable
fun SeekPreviewBubble(
    positionMs: Long,
    durationMs: Long,
    containerWidth: Dp,
    thumbnailUrl: String?,
    onAttachTexture: (TextureView) -> Unit,
    onDetachTexture: (TextureView) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bubbleWidth = 168.dp
    val density = LocalDensity.current
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val xDp = (containerWidth * fraction - bubbleWidth / 2).coerceIn(8.dp, (containerWidth - bubbleWidth - 8.dp).coerceAtLeast(8.dp))
    val xPx = with(density) { xDp.toPx() }.roundToInt()
    Column(modifier.offset { IntOffset(xPx, 0) }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(bubbleWidth, 94.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black)
                .border(2.dp, Color.White, RoundedCornerShape(8.dp)),
        ) {
            AsyncImage(model = thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop,
                placeholder = ColorPainter(Color.Black), modifier = Modifier.fillMaxSize())
            AndroidView(
                factory = { ctx -> TextureView(ctx).also(onAttachTexture) },
                onRelease = onDetachTexture,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(
            formatTime(positionMs), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 4.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
