package com.agxdarkroom.ui.darkroom

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.ui.components.unifiedPillTransition
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Borderless Pure-Black One UI 9 Darkroom Control Deck (NO card box, NO pill soup).
 * Renders directly on `StrataTheme.colors.canvas` and swaps cleanly between the 4 editor panels.
 */
@Composable
fun DarkroomControlDeck(
    activeTab: DarkroomToolTab,
    controls: DarkroomControlsState,
    baseEquivMm: Float,
    stockPreviewThumbs: Map<FilmStock, Bitmap>,
    fallbackThumb: Bitmap?,
    onSelectCropFactor: (Float) -> Unit,
    onRotate90: () -> Unit,
    onToggleFlipHorizontal: () -> Unit,
    onSelectCropAspect: (DarkroomCropAspect) -> Unit,
    onStraightenChange: (Float) -> Unit,
    onSelectStock: (FilmStock) -> Unit,
    onSelectLens: (LensProfile) -> Unit,
    onEnableAutoPair: () -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    onHalationChange: (Float) -> Unit,
    onGrainChange: (Float) -> Unit,
    onVignetteChange: (Float) -> Unit,
    onToggleDateStamp: () -> Unit,
    onToggleWbMode: () -> Unit,
    onExposureChange: (Float) -> Unit,
    onBlackPointChange: (Float) -> Unit,
    onTempChange: (Float) -> Unit,
    onTintChange: (Float) -> Unit,
    onEnlargerCChange: (Float) -> Unit,
    onEnlargerMChange: (Float) -> Unit,
    onEnlargerYChange: (Float) -> Unit,
    onToggleEmulsionMode: () -> Unit,
    onPushPullChange: (Float) -> Unit,
    onBleachBypassChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.canvas)
    ) {
        AnimatedContent(
            targetState = activeTab,
            transitionSpec = { motion.unifiedPillTransition() },
            label = "darkroomControlDeckSwap"
        ) { tab ->
            when (tab) {
                DarkroomToolTab.CROP -> CropPanel(
                    controls = controls,
                    baseEquivMm = baseEquivMm,
                    onSelectCropFactor = onSelectCropFactor,
                    onRotate90 = onRotate90,
                    onToggleFlipHorizontal = onToggleFlipHorizontal,
                    onSelectCropAspect = onSelectCropAspect,
                    onStraightenChange = onStraightenChange
                )

                DarkroomToolTab.STOCKS_OPTICS -> StocksOpticsPanel(
                    controls = controls,
                    stockPreviewThumbs = stockPreviewThumbs,
                    fallbackThumb = fallbackThumb,
                    onSelectStock = onSelectStock,
                    onSelectLens = onSelectLens,
                    onEnableAutoPair = onEnableAutoPair,
                    onOpticalStopChange = onOpticalStopChange,
                    onHalationChange = onHalationChange,
                    onGrainChange = onGrainChange,
                    onVignetteChange = onVignetteChange,
                    onToggleDateStamp = onToggleDateStamp
                )

                DarkroomToolTab.COLOR_LIGHT -> ColorLightPanel(
                    controls = controls,
                    onToggleWbMode = onToggleWbMode,
                    onExposureChange = onExposureChange,
                    onBlackPointChange = onBlackPointChange,
                    onTempChange = onTempChange,
                    onTintChange = onTintChange,
                    onEnlargerCChange = onEnlargerCChange,
                    onEnlargerMChange = onEnlargerMChange,
                    onEnlargerYChange = onEnlargerYChange
                )

                DarkroomToolTab.PHYSICS -> PhysicsPanel(
                    controls = controls,
                    onToggleEmulsionMode = onToggleEmulsionMode,
                    onPushPullChange = onPushPullChange,
                    onBleachBypassChange = onBleachBypassChange
                )

                DarkroomToolTab.MICROSCOPE -> Unit
            }
        }
    }
}
