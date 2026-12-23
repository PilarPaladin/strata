package com.agxdarkroom.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.agxdarkroom.ui.components.OneUiTokens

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
