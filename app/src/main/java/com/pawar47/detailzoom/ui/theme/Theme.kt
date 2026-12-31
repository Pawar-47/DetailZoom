package com.pawar47.detailzoom.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Ink = Color(0xFF050607)
val Panel = Color(0xFF0D0F12)
val PanelRaised = Color(0xFF171A1F)
val Brass = Color(0xFFE2B45A)
val BrassMuted = Color(0xFF8F7236)
val Paper = Color(0xFFF3F1EC)
val Mist = Color(0xFFB8C4CC)
val Line = Color(0xFF3A3F45)
val Alert = Color(0xFFFF6B5E)
val Steady = Color(0xFF6FCF97)
val AiBlue = Color(0xFF7FB8E6)

private val DetailZoomColors = darkColorScheme(
    primary = Brass,
    onPrimary = Color(0xFF1A1408),
    primaryContainer = Color(0xFF3B2E12),
    onPrimaryContainer = Color(0xFFF7DDA8),
    secondary = Mist,
    onSecondary = Color(0xFF101416),
    background = Ink,
    onBackground = Paper,
    surface = Panel,
    onSurface = Paper,
    surfaceVariant = PanelRaised,
    onSurfaceVariant = Mist,
    outline = Line,
    error = Alert,
    onError = Color(0xFF1B0705),
)

private val DetailZoomTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Light,
        fontSize = 34.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        letterSpacing = 0.4.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        letterSpacing = 0.3.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        letterSpacing = 0.6.sp,
    ),
)

@Composable
fun DetailZoomTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DetailZoomColors,
        typography = DetailZoomTypography,
        content = content,
    )
}
