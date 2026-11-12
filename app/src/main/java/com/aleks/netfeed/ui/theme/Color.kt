package com.aleks.netfeed.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Cyberpunk / Neon Glassmorphism Palette
val CyberBackground = Color(0xFF0A0E1A)       // Deep Cyberpunk Background
val CyberGlassSurface = Color(0xFF13182B)     // Semi-transparent Dark Blue Glass
val CyberGlassSurfaceAlpha = Color(0xFF13182B).copy(alpha = 0.85f)

// Neon Accent Colors
val NeonCyan = Color(0xFF00E5FF)               // Glowing Neon Cyan
val NeonMagenta = Color(0xFFD500F9)            // Glowing Neon Magenta / Purple
val NeonSky = Color(0xFF38BDF8)                // Soft Cyan Icon Highlight
val NeonGlowPurple = Color(0xFF3B0764)         // Background Radial Glow
val NeonGreen = Color(0xFF00FF66)              // Glowing Neon Green Indicator
val EmeraldAccent = Color(0xFF10B981)          // Emerald Accent
val CyberBorderUnfocused = Color(0xFF1E293B)   // Unfocused Input Border

// Reusable Cyberpunk Gradients
val NeonGradient = Brush.horizontalGradient(
    colors = listOf(NeonCyan, NeonMagenta)
)

val NeonBorderGradient = Brush.linearGradient(
    colors = listOf(NeonCyan, NeonMagenta)
)

// Legacy Palette Support
val IndigoPrimary = NeonCyan
val IndigoPrimaryDark = Color(0xFF13182B)
val DarkBackground = CyberBackground
val DarkSurface = CyberGlassSurface
val DarkSurfaceVariant = Color(0xFF1E2640)

// Text & Details
val TextPrimary = Color(0xFFFFFFFF)            // Crisp White
val TextSecondary = Color(0xFF94A3B8)          // Light Slate Gray
val TextPlaceholder = Color(0xFF64748B)        // Placeholder Gray

// Cyberpunk Avatar Palette
val AvatarColors = listOf(
    Color(0xFF00E5FF), // Neon Cyan
    Color(0xFFD500F9), // Neon Magenta
    Color(0xFF00FF66), // Neon Green
    Color(0xFF38BDF8), // Neon Sky
    Color(0xFFF59E0B), // Neon Amber
    Color(0xFFEC4899)  // Neon Pink
)
