package com.example.carwithin.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 暗色仪表盘主题：低亮度、高对比，适合骑行/车载环境。 */
private val Instrument = darkColorScheme(
    primary = Color(0xFF7CFFB2),
    onPrimary = Color(0xFF00210F),
    primaryContainer = Color(0xFF0C2A1B),
    onPrimaryContainer = Color(0xFFB9FFD4),
    secondary = Color(0xFFFFC857),
    onSecondary = Color(0xFF2A1B00),
    secondaryContainer = Color(0xFF332400),
    onSecondaryContainer = Color(0xFFFFE0A3),
    tertiary = Color(0xFF6FD4FF),
    onTertiary = Color(0xFF00202B),
    background = Color(0xFF050A16),
    onBackground = Color(0xFFE8EDF7),
    surface = Color(0xFF0C1528),
    onSurface = Color(0xFFE8EDF7),
    surfaceVariant = Color(0xFF15213A),
    onSurfaceVariant = Color(0xFF9AA9C2),
    outline = Color(0xFF2B3B59),
    outlineVariant = Color(0xFF1D2A44),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2A0000),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp),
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
