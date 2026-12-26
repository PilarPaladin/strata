package com.agxdarkroom.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Centralized Samsung One UI 9 semantic color palette for Strata.
 * All screens and reusable components MUST read from [StrataTheme.colors] rather than
 * using raw Color(0x...) literals or Material 3 defaults.
 */
@Immutable
data class StrataColors(
    val canvas: Color = Color(0xFF000000),
    val surfaceCapsule: Color = Color(0xFF1E1E20),
    val surfaceActive: Color = Color(0xFF3A3A3D),
    val surfaceSheet: Color = Color(0xFF171719),
    val surfaceSheetGroup: Color = Color(0xFF232326),
    val surfaceChipFilled: Color = Color(0xFFFFFFFF),
    val onSurfaceChipFilled: Color = Color(0xFF000000),
    val hairlineBorder: Color = Color(0x10FFFFFF),
    val sheetDivider: Color = Color(0x14FFFFFF),
    val accentPrimary: Color = Color(0xFFFFD426),
    val accentDate: Color = Color(0xFFFF5A1F),
    val accentDateWarm: Color = Color(0xFFFF6B2B),
    val favoriteHeart: Color = Color(0xFFFF453A),
    val danger: Color = Color(0xFFFF453A),
    val scrimFrosted: Color = Color(0xB3000000),
    val scrimPillLight: Color = Color(0x73000000),
    val scrimOverlayChip: Color = Color(0x26FFFFFF),
    val scrimShutterFlash: Color = Color(0xB8000000),
    val textPrimary: Color = Color(0xFFFAFAFA),
    val textSecondary: Color = Color(0xFFA1A1AA),
    val textMuted: Color = Color(0xFF6B6B72),
    val gridLine: Color = Color(0x38FFFFFF),
    val levelerRing: Color = Color(0x59FFFFFF),
    val levelerCrosshair: Color = Color(0xCCFFFFFF),
    val shutterFill: Color = Color(0xFFFFFFFF),
    val tickMinor: Color = Color(0x66FFFFFF),
    val tickMajor: Color = Color(0xB8FFFFFF),
    // Emulsion & Microscope physical spectral layer colors
    val layerBlue: Color = Color(0xFF4F8BFF),
    val layerGreen: Color = Color(0xFF34D399),
    val layerRed: Color = Color(0xFFFF4D5A),
    val layerCyan: Color = Color(0xFF22D3EE),
    val layerMagenta: Color = Color(0xFFF472B6),
    val layerYellow: Color = Color(0xFFFACC15),
    val layerSilver: Color = Color(0xFFD4D4D8),
    // Device thermal status tokens
    val thermalOk: Color = Color(0xFF34D399),
    val thermalWarn: Color = Color(0xFFFBBF24),
    val thermalHot: Color = Color(0xFFFF453A)
)

/**
 * Centralized One UI 9 shape system.
 */
@Immutable
data class StrataShapes(
    val capsule: Shape = CircleShape,
    val subBar: Shape = RoundedCornerShape(22.dp),
    val dateBar: Shape = CircleShape,
    val aspectPopover: Shape = CircleShape,
    val stockThumb: Shape = RoundedCornerShape(11.dp),
    val sheetTop: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    val sheetGroup: Shape = RoundedCornerShape(20.dp)
)

/**
 * Centralized One UI 9 motion language — one cohesive animation grammar across all pills & decks:
 * - Decelerate enter (`OneUiEasing`) + crisp exit (`OneUiExitEasing`)
 * - Critically damped (`DampingRatioNoBouncy`) layout springs so animated widths, heights,
 *   gliding pill indicators, and paddings NEVER overshoot or go negative.
 */
@Immutable
data class StrataMotion(
    val oneUiEasing: Easing = OneUiEasing,
    val oneUiExitEasing: Easing = OneUiExitEasing,
    val durationFastMs: Int = 170,
    val durationMediumMs: Int = 240,
    val durationMorphMs: Int = 280,
    val durationFadeMs: Int = 140
) {
    fun <T> fastTween(): TweenSpec<T> = tween(durationMillis = durationFastMs, easing = oneUiEasing)
    fun <T> mediumTween(): TweenSpec<T> = tween(durationMillis = durationMediumMs, easing = oneUiEasing)
    fun <T> morphTween(): TweenSpec<T> = tween(durationMillis = durationMorphMs, easing = oneUiEasing)
    fun <T> fadeTween(): TweenSpec<T> = tween(durationMillis = durationFadeMs, easing = oneUiEasing)
    fun <T> exitTween(): TweenSpec<T> = tween(durationMillis = durationFadeMs, easing = oneUiExitEasing)

    /** Critically damped snappy spring (zero overshoot) for gliding active pills & indicator bounds. */
    fun <T> springSnappy(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 520f
    )

    /** Critically damped smooth spring (zero overshoot) for capsule width/height & frame aspect morphs. */
    fun <T> springMorph(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 380f
    )

    /** Gentle tactile spring strictly for visual-only graphicsLayer press/scale micro-interactions. */
    fun <T> springTactile(): SpringSpec<T> = spring(
        dampingRatio = 0.78f,
        stiffness = 480f
    )

    companion object {
        val OneUiEasing: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
        val OneUiExitEasing: Easing = CubicBezierEasing(0.4f, 0f, 0.6f, 1f)
    }
}

/**
 * Centralized One UI 9 typography tokens with tabular numerals for camera readouts.
 */
@Immutable
data class StrataTypography(
    val sheetTitle: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        letterSpacing = (-0.3).sp
    ),
    val sheetSubtitle: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp
    ),
    val topBarRatio: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        fontFeatureSettings = "tnum"
    ),
    val topBarDate: TextStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum"
    ),
    val capsuleLabel: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        fontFeatureSettings = "tnum"
    ),
    val capsuleLabelActive: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        fontFeatureSettings = "tnum"
    ),
    val chipLabel: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp
    ),
    val chipLabelActive: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp
    ),
    val caption: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp
    ),
    val captionTabular: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        fontFeatureSettings = "tnum"
    ),
    val counter: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        fontFeatureSettings = "tnum"
    ),
    val listKey: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp
    ),
    val listValue: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp
    )
)

/**
 * Centralized One UI 9 ergonomic spacing & edge-to-edge bottom clearance constants.
 * Ensures no interactive control, text caption, sheet button, or popup action ever collides
 * with Samsung's bottom gesture navigation bar or 3-button nav bar.
 */
@Immutable
data class StrataSpacing(
    /** Minimum gesture-zone floor when gesture hint is hidden or Dialog insets report 0. */
    val minNavBarFloor: Dp = 16.dp,
    /** Ergonomic blank-black buffer below Camera shutter row (fits cleanly below full 3:4 preview). */
    val cameraShutterBottomBuffer: Dp = 22.dp,
    /** Visual breathing room above navigation bar for Viewer pills, inline bars, & details panel. */
    val viewerBottomBuffer: Dp = 16.dp,
    /** Visual breathing room above navigation bar for bottom-anchored One UI popup dialogs. */
    val popupBottomBuffer: Dp = 16.dp,
    /** Visual breathing room above navigation bar inside ModalBottomSheets. */
    val sheetBottomBuffer: Dp = 20.dp,
    /** Extra scroll clearance below the last row in Film Roll / Recycle Bin grids. */
    val gridBottomBuffer: Dp = 20.dp,
    /** Visual breathing room below Darkroom bottom nav bar above gesture bar. */
    val darkroomBottomNavBuffer: Dp = 12.dp,
    /** Visual breathing room below Microscope control deck above gesture bar. */
    val microscopeBottomBuffer: Dp = 14.dp
)

val LocalStrataColors = staticCompositionLocalOf { StrataColors() }
val LocalStrataShapes = staticCompositionLocalOf { StrataShapes() }
val LocalStrataMotion = staticCompositionLocalOf { StrataMotion() }
val LocalStrataTypography = staticCompositionLocalOf { StrataTypography() }
val LocalStrataSpacing = staticCompositionLocalOf { StrataSpacing() }

object StrataTheme {
    val colors: StrataColors
        @Composable
        @ReadOnlyComposable
        get() = LocalStrataColors.current

    val shapes: StrataShapes
        @Composable
        @ReadOnlyComposable
        get() = LocalStrataShapes.current

    val motion: StrataMotion
        @Composable
        @ReadOnlyComposable
        get() = LocalStrataMotion.current

    val typography: StrataTypography
        @Composable
        @ReadOnlyComposable
        get() = LocalStrataTypography.current

    val spacing: StrataSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalStrataSpacing.current
}

@Composable
fun StrataTheme(
    colors: StrataColors = StrataColors(),
    shapes: StrataShapes = StrataShapes(),
    motion: StrataMotion = StrataMotion(),
    typography: StrataTypography = StrataTypography(),
    spacing: StrataSpacing = StrataSpacing(),
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalStrataColors provides colors,
        LocalStrataShapes provides shapes,
        LocalStrataMotion provides motion,
        LocalStrataTypography provides typography,
        LocalStrataSpacing provides spacing,
        content = content
    )
}
