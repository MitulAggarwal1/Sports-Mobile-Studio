package com.golfcam.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val GolfCamColors = darkColorScheme(
    primary = Color(0xFF76D6A2),
    onPrimary = Color(0xFF003920),
    secondary = Color(0xFFAACFB8),
    background = Color(0xFF0B1210),
    surface = Color(0xFF121B18),
    surfaceVariant = Color(0xFF1C2924),
    onSurface = Color(0xFFE5F0E9),
    onSurfaceVariant = Color(0xFFB7C9BE),
    error = Color(0xFFFFB4AB)
)

@Composable
fun GolfCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = GolfCamColors, content = content)
}
