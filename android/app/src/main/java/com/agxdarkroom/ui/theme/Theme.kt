package com.agxdarkroom.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.agxdarkroom.ui.components.OneUiTokens

object AgxColors {
    val PureBlack = OneUiTokens.CanvasBlack
    val ElevatedDark = Color(0xFF0E0E10)
    val SurfaceCard = OneUiTokens.TraySurface
    val BorderSubtle = OneUiTokens.Hairline
    val AmberSafelight = OneUiTokens.FilmAmber
    val AmberDim = Color(0xFF664800)
    val WarmWhite = OneUiTokens.TextPrimary
    val MutedText = OneUiTokens.TextSecondary
    val CyanAccent = OneUiTokens.CyanFilter
    val MagentaAccent = OneUiTokens.MagentaFilter
    val YellowAccent = OneUiTokens.YellowFilter
    val ThermalOk = OneUiTokens.ThermalOk
    val ThermalWarn = OneUiTokens.ThermalWarn
    val ThermalHot = OneUiTokens.ThermalHot
}

private val AgxOneUiColorScheme = darkColorScheme(
    primary = OneUiTokens.SamsungBlue,
    onPrimary = OneUiTokens.TextPrimary,
    primaryContainer = OneUiTokens.ChipInactive,
    onPrimaryContainer = OneUiTokens.TextPrimary,
    secondary = OneUiTokens.ChipActiveFill,
    onSecondary = OneUiTokens.ChipActiveText,
    background = OneUiTokens.CanvasBlack,
    onBackground = OneUiTokens.TextPrimary,
    surface = OneUiTokens.TraySurface,
    onSurface = OneUiTokens.TextPrimary,
    surfaceVariant = OneUiTokens.ChipInactive,
    onSurfaceVariant = OneUiTokens.TextSecondary,
    outline = OneUiTokens.Hairline
)

private val AgxOneUiTypography = Typography(
    titleLarge = OneUiTokens.TitleStyle,
    titleMedium = OneUiTokens.ReadoutStyle,
    labelLarge = OneUiTokens.PillStyle,
    labelMedium = OneUiTokens.TabularCaptionStyle,
    labelSmall = OneUiTokens.BarLabelStyle,
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        color = OneUiTokens.TextPrimary
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        color = OneUiTokens.TextSecondary
    )
)

@Composable
fun AgxDarkroomTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AgxOneUiColorScheme,
        typography = AgxOneUiTypography,
        content = content
    )
}
