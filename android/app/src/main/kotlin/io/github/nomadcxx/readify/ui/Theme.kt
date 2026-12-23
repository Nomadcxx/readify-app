package io.github.nomadcxx.readify.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The extension's indigo to violet. */
val BrandGradient = Brush.linearGradient(listOf(Color(0xFF4F46E5), Color(0xFF7C3AED)))

/** Tells voices apart at a glance. White letters are readable on all of them. */
private val VoiceGradients = listOf(
    0xFF4F46E5 to 0xFF7C3AED,
    0xFF00786F to 0xFF00809D,
    0xFFC10048 to 0xFFA800B7,
    0xFFBB4D00 to 0xFFC10007,
    0xFF1447E6 to 0xFF0069A8,
).map { (from, to) -> Brush.linearGradient(listOf(Color(from), Color(to))) }

fun voiceGradient(name: String) = VoiceGradients[Math.floorMod(name.hashCode(), VoiceGradients.size)]

private val Light = lightColorScheme(
    primary = Color(0xFF4F39F6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = Color(0xFF372AAC),
    secondaryContainer = Color(0xFFE0E7FF),
    onSecondaryContainer = Color(0xFF312C85),
    background = Color(0xFFFAFAFA), // also in the reader page and colors.xml
    onBackground = Color(0xFF18181B),
    surface = Color.White,
    onSurface = Color(0xFF18181B),
    onSurfaceVariant = Color(0xFF52525B),
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    inverseSurface = Color(0xFF27272A),
    inverseOnSurface = Color(0xFFF4F4F5),
    inversePrimary = Color(0xFFA3B3FF),
    surfaceContainerHigh = Color(0xFFF4F4F5),
    surfaceContainerHighest = Color(0xFFE4E4E7),
    outline = Color(0xFF71717B),
    outlineVariant = Color(0xFFE4E4E7),
    error = Color(0xFFC10007),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF5B4BFA),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF26215A),
    onPrimaryContainer = Color(0xFFA3B3FF),
    secondaryContainer = Color(0xFF2A2660),
    onSecondaryContainer = Color(0xFFE0E7FF),
    background = Color(0xFF09090B), // also in the reader page and colors.xml
    onBackground = Color(0xFFF4F4F5),
    surface = Color(0xFF18181B),
    onSurface = Color(0xFFF4F4F5),
    onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceContainerLow = Color(0xFF18181B),
    surfaceContainer = Color(0xFF27272A),
    inverseSurface = Color(0xFF3F3F46),
    inverseOnSurface = Color(0xFFF4F4F5),
    inversePrimary = Color(0xFFA3B3FF),
    surfaceContainerHigh = Color(0xFF27272A),
    surfaceContainerHighest = Color(0xFF3F3F46),
    outline = Color(0xFF71717B),
    outlineVariant = Color(0xFF2E2E33),
    error = Color(0xFFFF6467),
)

/** Literata is for what is read, the phone's own typeface for what is pressed. */
@Composable
fun readingStyle(): TextStyle {
    val assets = LocalContext.current.assets
    val family = remember(assets) {
        FontFamily(
            Font("fonts/literata.ttf", assets, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
        )
    }
    return TextStyle(fontFamily = family, fontSize = 19.sp, lineHeight = 30.sp)
}

@Composable
fun ReadifyTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Dark else Light,
    shapes = Shapes(
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(24.dp),
        extraLarge = RoundedCornerShape(28.dp),
    ),
    typography = Typography().run {
        copy(
            headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
            titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            labelLarge = labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            bodyMedium = bodyMedium.copy(letterSpacing = 0.sp),
            bodySmall = bodySmall.copy(fontSize = 13.sp, letterSpacing = 0.sp),
        )
    },
    content = content,
)
