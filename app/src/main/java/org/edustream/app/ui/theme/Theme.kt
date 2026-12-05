package org.edustream.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val BrandRed = Color(0xFFFF0033)
val Background = Color(0xFF0F0F0F)
val Surface2 = Color(0xFF272727)
val TextPrimary = Color(0xFFF1F1F1)
val TextSecondary = Color(0xFFAAAAAA)
val LinkBlue = Color(0xFF3EA6FF)

private val Colors = darkColorScheme(
    primary = BrandRed,
    onPrimary = Color.White,
    secondary = LinkBlue,
    onSecondary = Color.Black,
    background = Background,
    onBackground = TextPrimary,
    surface = Background,
    onSurface = TextPrimary,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = Color(0xFF0A0A0A),
    surfaceContainerLow = Color(0xFF181818),
    surfaceContainer = Color(0xFF212121),
    surfaceContainerHigh = Color(0xFF282828),
    surfaceContainerHighest = Color(0xFF303030),
    outline = Color(0xFF3F3F3F),
    outlineVariant = Color(0xFF303030),
    error = Color(0xFFFF6B6B),
)

private val Type = Typography().let { t ->
    t.copy(
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Medium),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
    )
}

@Composable
fun EduStreamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Type, content = content)
}
