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

private val DefaultStrataColors = StrataColors()

private val StrataMaterialColorScheme = darkColorScheme(
    primary = DefaultStrataColors.accentPrimary,
    onPrimary = DefaultStrataColors.onSurfaceChipFilled,
    primaryContainer = DefaultStrataColors.surfaceCapsule,
    onPrimaryContainer = DefaultStrataColors.textPrimary,
    secondary = DefaultStrataColors.surfaceChipFilled,
    onSecondary = DefaultStrataColors.onSurfaceChipFilled,
    background = DefaultStrataColors.canvas,
    onBackground = DefaultStrataColors.textPrimary,
    surface = DefaultStrataColors.surfaceSheet,
    onSurface = DefaultStrataColors.textPrimary,
    surfaceVariant = DefaultStrataColors.surfaceSheetGroup,
    onSurfaceVariant = DefaultStrataColors.textSecondary,
    outline = DefaultStrataColors.hairlineBorder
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
        color = DefaultStrataColors.textPrimary
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        color = DefaultStrataColors.textSecondary
    )
)

@Composable
fun AgxDarkroomTheme(content: @Composable () -> Unit) {
    StrataTheme {
        MaterialTheme(
            colorScheme = StrataMaterialColorScheme,
            typography = AgxOneUiTypography,
            content = content
        )
    }
}
