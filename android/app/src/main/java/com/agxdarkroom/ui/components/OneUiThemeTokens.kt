package com.agxdarkroom.ui.components

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Samsung One UI 6/7 pure-OLED design tokens for AgX Darkroom v3.0.
 */
object OneUiTokens {
    // Surfaces & Palette
    val CanvasBlack = Color(0xFF000000)
    val TraySurface = Color(0xFF17171A)
    val ElevatedSheet = Color(0xFF1F1F24)
    val ChipInactive = Color(0xFF242428)
    val ChipActiveFill = Color(0xFFFFFFFF)
    val ChipActiveText = Color(0xFF000000)
    val SamsungBlue = Color(0xFF387AFF)
    val Hairline = Color(0xFF2C2C32)

    // Text & Ticks
    val TextPrimary = Color(0xFFFAFAFA)
    val TextSecondary = Color(0xFFA1A1AA)
    val TickMuted = Color(0xFF63636E)

    // Functional Darkroom Accents
    val FilmAmber = Color(0xFFFFB74D)
    val CyanFilter = Color(0xFF38BDF8)
    val MagentaFilter = Color(0xFFF472B6)
    val YellowFilter = Color(0xFFFACC15)
    val ThermalOk = Color(0xFF34D399)
    val ThermalWarn = Color(0xFFF59E0B)
    val ThermalHot = Color(0xFFEF4444)
    val DangerRed = Color(0xFFEF4444)

    // Corner Radii & Shapes
    val TrayCornerRadius = 24.dp
    val CardCornerRadius = 16.dp
    val ThumbCornerRadius = 10.dp
    val TrayShape = RoundedCornerShape(TrayCornerRadius)
    val TopSheetShape = RoundedCornerShape(topStart = TrayCornerRadius, topEnd = TrayCornerRadius)
    val CardShape = RoundedCornerShape(CardCornerRadius)
    val ThumbShape = RoundedCornerShape(ThumbCornerRadius)
    val PillShape = CircleShape

    // Proportions & Heights
    val TopBarHeight = 52.dp
    val BottomToolBarHeight = 64.dp
    val TrayMinHeight = 116.dp
    val TrayMaxHeight = 128.dp
    val TouchTargetMin = 48.dp
    val SidePadding = 16.dp
    val IconSize = 24.dp

    // Camera Controls
    val ShutterOuterSize = 76.dp
    val ShutterInnerSize = 62.dp
    val CameraSideActionSize = 48.dp
    val FocalPillStripHeight = 36.dp

    // Ruler Dial Geometry
    val RulerTotalHeight = 56.dp
    val RulerReadoutHeight = 20.dp
    val RulerTrackHeight = 36.dp
    val RulerMinorPitch = 8.dp
    const val RulerMajorEvery = 5

    // Typography (scales cleanly with system font size)
    val TitleStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        letterSpacing = (-0.2).sp,
        color = TextPrimary
    )

    val ReadoutStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        fontFeatureSettings = "tnum",
        color = TextPrimary
    )

    val PillStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        color = TextPrimary
    )

    val BarLabelStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        color = TextSecondary
    )

    val TabularCaptionStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        fontFeatureSettings = "tnum",
        color = TextSecondary
    )
}
