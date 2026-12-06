package com.example.carwithin.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 深夜座舱配色：低亮度、低饱和、单一薄荷主色。
 *
 * 页面背景接近纯黑蓝，卡片使用 surfaceContainer* 的层级色差，而不是 1dp 描边；
 * 这样在 OLED 上更干净，也更接近 Material 3 的 tonal surface 体系。
 */
private val Instrument = darkColorScheme(
    primary = Color(0xFF9BE7C4),
    onPrimary = Color(0xFF003824),
    primaryContainer = Color(0xFF143D2E),
    onPrimaryContainer = Color(0xFFB9F5D7),
    secondary = Color(0xFFD9C08A),
    onSecondary = Color(0xFF3A2C00),
    secondaryContainer = Color(0xFF173B2E),
    onSecondaryContainer = Color(0xFFB9F5D7),
    tertiary = Color(0xFF9CC7FF),
    onTertiary = Color(0xFF00325B),
    tertiaryContainer = Color(0xFF17324D),
    onTertiaryContainer = Color(0xFFCFE5FF),
    background = Color(0xFF070C14),
    onBackground = Color(0xFFE7EDF6),
    surface = Color(0xFF0B111B),
    onSurface = Color(0xFFE7EDF6),
    surfaceVariant = Color(0xFF141D2A),
    onSurfaceVariant = Color(0xFF9AA8BC),
    surfaceContainerLowest = Color(0xFF080D15),
    surfaceContainerLow = Color(0xFF0D1520),
    surfaceContainer = Color(0xFF111A26),
    surfaceContainerHigh = Color(0xFF16202E),
    surfaceContainerHighest = Color(0xFF1B2736),
    outline = Color(0xFF344255),
    outlineVariant = Color(0xFF202C3D),
    error = Color(0xFFFF8F8F),
    onError = Color(0xFF3B0909),
    errorContainer = Color(0xFF3B1518),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun CarWithinTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Instrument,
        typography = Typography,
        shapes = AppShapes,
        content = content,
    )
}
