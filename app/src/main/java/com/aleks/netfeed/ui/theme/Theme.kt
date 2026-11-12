package com.aleks.netfeed.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val CyberColorScheme = darkColorScheme(
    primary = NeonCyan,
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF13182B),
    onPrimaryContainer = Color.White,
    secondary = NeonMagenta,
    onSecondary = Color.White,
    background = CyberBackground,
    onBackground = TextPrimary,
    surface = CyberGlassSurface,
    onSurface = TextPrimary,
    surfaceVariant = Color(0xFF1E2640),
    onSurfaceVariant = TextSecondary,
    outline = CyberBorderUnfocused,
    error = Color(0xFFFF1744)
)

@Composable
fun NetFeedTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CyberColorScheme,
        typography = Typography,
        content = content
    )
}
