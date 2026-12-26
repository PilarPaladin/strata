package com.agxdarkroom.ui.darkroom

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.NativeLut3D
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.ui.camera.FilmStripThumbRenderer
import com.agxdarkroom.ui.components.AboutStrataSheet
import com.agxdarkroom.ui.filmroll.OneUiSavePopupDialog
import com.agxdarkroom.ui.filmroll.SaveModalMode
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * One UI 9 Darkroom Editor Screen:
 * - Strictly `StrataTheme`, dynamic `Modifier.weight(1f)` photo stage, zero hardcoded device offsets
 * - Minimal Top Bar (`<`, `<|>`, `Save`, `⋮`)
 * - Dynamic Canvas with deep-pinch (>60×) auto-transition into 3D Grain Microscope, Split Compare,
 *   Crop brackets, optional compact Telemetry HUD, and floating MC Stale / `POS · NEG · RAW` row
 * - Borderless pure-black Control Deck (Crop, Stocks & Optics, Color & Light [default], Physics)
 * - 5-tab icon-only Bottom Navigation Bar with generous safe gesture-bar padding
 * - Shared One UI bottom-anchored Save popup dialog (Quick Develop / Studio Develop / Original DNG)
 */
@Composable
fun DarkroomScreen(
    viewModel: DarkroomViewModel,
    onBack: () -> Unit,
    onOpenMicroscope: (initialU: Float, initialV: Float) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val colors = StrataTheme.colors
    val uiState by viewModel.uiState.collectAsState()
    val controls = uiState.controls

    // Default active tab: Color & Light
    var activeTabName by rememberSaveable { mutableStateOf(DarkroomToolTab.COLOR_LIGHT.name) }
    val activeTab = DarkroomToolTab.entries
        .firstOrNull { it.name == activeTabName && it != DarkroomToolTab.MICROSCOPE }
        ?: DarkroomToolTab.COLOR_LIGHT

    var showTelemetryHud by rememberSaveable { mutableStateOf(false) }
    var overflowMenuExpanded by remember { mutableStateOf(false) }
    var showSavePopup by remember { mutableStateOf(false) }
    var showAboutSheet by remember { mutableStateOf(false) }

    val dngPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadDngFromUri(uri)
        }
    }

    LaunchedEffect(uiState.pendingShareIntent) {
        val shareIntent = uiState.pendingShareIntent ?: return@LaunchedEffect
        context.startActivity(Intent.createChooser(shareIntent, "Share sRGB JPEG"))
        viewModel.clearPendingShareIntent()
    }

    // Keep thermal & JVM heap telemetry fresh every 2s while Telemetry HUD is visible
    LaunchedEffect(showTelemetryHud) {
        while (showTelemetryHud) {
            viewModel.refreshDeviceHealthTelemetry()
            delay(2000L)
        }
    }

    // LUT-graded miniature 96×96 stock thumbnails for the Stocks & Optics -> Film strip
    val bakedLuts = remember { mutableStateMapOf<FilmStock, NativeLut3D>() }
    val thumbSource = uiState.neutralCompareBitmap ?: uiState.primaryBitmap
    val stockPreviewThumbs by produceState<Map<FilmStock, Bitmap>>(
        initialValue = emptyMap(),
        key1 = uiState.activeNegativeId,
        key2 = thumbSource != null,
        key3 = activeTab == DarkroomToolTab.STOCKS_OPTICS
    ) {
        if (activeTab != DarkroomToolTab.STOCKS_OPTICS) return@produceState
        val base = thumbSource ?: return@produceState
        val luts = if (bakedLuts.size == FilmStock.entries.size) {
            bakedLuts.toMap()
        } else {
            withContext(Dispatchers.IO) {
                FilmStock.entries.associateWith { stock ->
                    bakedLuts[stock] ?: app.pipelineManager.bakeViewfinderLut3D(stock, 0f)
                }
            }.also { bakedLuts.putAll(it) }
        }
        value = withContext(Dispatchers.Default) {
            val side = minOf(base.width, base.height).coerceAtLeast(1)
            val cropX = ((base.width - side) / 2).coerceAtLeast(0)
            val cropY = ((base.height - side) / 2).coerceAtLeast(0)
            val square = if (base.width != base.height) {
                Bitmap.createBitmap(base, cropX, cropY, side, side)
            } else {
                base
            }
            val scaled = if (square.width > 96 || square.height > 96) {
                Bitmap.createScaledBitmap(square, 96, 96, true).also {
                    if (square !== base) square.recycle()
                }
            } else {
                square
            }
            FilmStock.entries.associateWith { stock ->
                FilmStripThumbRenderer.applyLut3D(scaled, luts[stock])
            }.also { resultMap ->
                if (scaled !== base && !scaled.isRecycled && resultMap.values.none { it === scaled }) {
                    scaled.recycle()
                }
            }
        }
    }

    // Stepped BackHandler inside Darkroom (P1 #25): Telemetry HUD -> cancel active MC bath -> exit Crop tab -> exit Darkroom
    BackHandler(enabled = showTelemetryHud || uiState.bathStatus.isActive || activeTab == DarkroomToolTab.CROP) {
        when {
            showTelemetryHud -> showTelemetryHud = false
            uiState.bathStatus.isActive -> viewModel.cancelFullResMcDevelopment()
            activeTab == DarkroomToolTab.CROP -> activeTabName = DarkroomToolTab.COLOR_LIGHT.name
        }
    }

    LaunchedEffect(activeTab, uiState.primaryBitmapHasBakedGeometry) {
        if (activeTab == DarkroomToolTab.CROP && uiState.primaryBitmapHasBakedGeometry) {
            viewModel.clearBakedGeometryForInteractiveCrop()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .statusBarsPadding()
    ) {
        DarkroomTopBar(
            previewMode = controls.previewMode,
            hasLoadedNegative = uiState.metadata != null,
            splitCompareActive = controls.splitScreenEnabled,
            saveEnabled = uiState.metadata != null && !uiState.isExporting,
            telemetryHudActive = showTelemetryHud,
            overflowMenuExpanded = overflowMenuExpanded,
            onBackClick = { onBack() },
            onToggleSplitCompare = { viewModel.toggleSplitScreen(!controls.splitScreenEnabled) },
            onSelectPreviewMode = { viewModel.selectPreviewMode(it) },
            onSaveClick = { showSavePopup = true },
            onOverflowExpandedChange = { overflowMenuExpanded = it },
            onToggleTelemetryHud = {
                val next = !showTelemetryHud
                if (next) viewModel.refreshDeviceHealthTelemetry()
                showTelemetryHud = next
            },
            onImportDng = { dngPicker.launch(arrayOf("*/*")) },
            onOpenAbout = { showAboutSheet = true }
        )

        DarkroomCanvas(
            uiState = uiState,
            telemetryFlow = viewModel.telemetryState,
            bathStatusFlow = viewModel.bathStatusState,
            activeTab = activeTab,
            showTelemetryHud = showTelemetryHud,
            onDismissTelemetryHud = { showTelemetryHud = false },
            onRedevelopFullResMc = { viewModel.redevelopFullResMc() },
            onCancelMcDevelopment = { viewModel.cancelFullResMcDevelopment() },
            onRevertEdits = { viewModel.revertEditsToCaptureDefaults() },
            onUpdateSplitPosition = { viewModel.updateSplitPosition(it) },
            onUpdateCropRect = { l, t, r, b -> viewModel.updateCropRect(l, t, r, b) },
            onPinchIntoMicroscope = { u, v ->
                if (!uiState.isExporting) {
                    viewModel.prepareForMicroscope()
                    onOpenMicroscope(u, v)
                }
            },
            onRequestNeutralCompare = { viewModel.ensureNeutralCompareBitmap() },
            onImportDngClick = { dngPicker.launch(arrayOf("*/*")) },
            onLoadSyntheticClick = { viewModel.loadSyntheticCalibrationChart() },
            onDismissStatusBanner = { viewModel.dismissStatusBanner() },
            modifier = Modifier.weight(1f)
        )

        DarkroomControlDeck(
            activeTab = activeTab,
            controls = controls,
            baseEquivMm = uiState.baseEquivMm,
            stockPreviewThumbs = stockPreviewThumbs,
            fallbackThumb = thumbSource,
            onSelectCropFactor = { viewModel.selectCropFactor(it) },
            onRotate90 = { viewModel.rotate90Clockwise() },
            onToggleFlipHorizontal = { viewModel.toggleFlipHorizontal() },
            onSelectCropAspect = { viewModel.selectCropAspect(it) },
            onStraightenChange = { viewModel.updateStraightenDegrees(it) },
            onSelectStock = { viewModel.selectStock(it) },
            onSelectLens = { viewModel.selectLensProfile(it) },
            onEnableAutoPair = { viewModel.enableAutoPairLens() },
            onOpticalStopChange = { viewModel.updateOpticalStop(it) },
            onHalationChange = { v -> viewModel.updateControls { it.copy(halationStrength = v) } },
            onGrainChange = { v -> viewModel.updateControls { it.copy(grainStrength = v) } },
            onVignetteChange = { viewModel.updateVignetteStrength(it) },
            onToggleDateStamp = { viewModel.toggleQuartzDateStamp() },
            onToggleWbMode = {
                val next = if (controls.wbMode == WbMode.PURE_ANALOG_ENLARGER) {
                    WbMode.ASSISTED_STOCK_NATIVE
                } else {
                    WbMode.PURE_ANALOG_ENLARGER
                }
                viewModel.selectWbMode(next)
            },
            onExposureChange = { ev -> viewModel.updateControls { it.copy(exposureEv = ev) } },
            onBlackPointChange = { bp -> viewModel.updateBlackPoint(bp) },
            onTempChange = { v -> viewModel.updateControls { it.copy(tempShiftK = v) } },
            onTintChange = { v -> viewModel.updateControls { it.copy(tintShift = v) } },
            onEnlargerCChange = { v -> viewModel.updateEnlargerFiltration { it.copy(enlargerC = v) } },
            onEnlargerMChange = { v -> viewModel.updateEnlargerFiltration { it.copy(enlargerM = v) } },
            onEnlargerYChange = { v -> viewModel.updateEnlargerFiltration { it.copy(enlargerY = v) } },
            onToggleEmulsionMode = {
                val next = if (controls.emulsionMode == EmulsionMode.MONTE_CARLO) {
                    EmulsionMode.HYBRID
                } else {
                    EmulsionMode.MONTE_CARLO
                }
                viewModel.selectEmulsionMode(next)
            },
            onPushPullChange = { viewModel.updatePushPullStops(it) },
            onBleachBypassChange = { viewModel.updateBleachBypass(it) }
        )

        DarkroomBottomNav(
            activeTab = activeTab,
            hasLoadedNegative = uiState.metadata != null && !uiState.isExporting,
            onSelectTab = { tab ->
                if (tab != DarkroomToolTab.MICROSCOPE) {
                    activeTabName = tab.name
                }
            },
            onOpenMicroscope = {
                if (!uiState.isExporting) {
                    viewModel.prepareForMicroscope()
                    onOpenMicroscope(0.5f, 0.5f)
                }
            }
        )
    }

    if (showSavePopup) {
        OneUiSavePopupDialog(
            stockName = controls.stock.displayName,
            isBusy = uiState.isExporting,
            initialMode = SaveModalMode.SAVE,
            onSaveQuick = {
                showSavePopup = false
                viewModel.saveQuickToStrataGallery()
            },
            onSaveStudio = {
                showSavePopup = false
                viewModel.saveStudioToStrataGallery()
            },
            onExportQuick = {
                showSavePopup = false
                viewModel.quickDevelopDisplayP3Jpeg()
            },
            onExportStudio = {
                showSavePopup = false
                viewModel.studioDevelopDisplayP3Jpeg()
            },
            onExportOriginalDng = {
                showSavePopup = false
                viewModel.exportOriginalDng()
            },
            onDismiss = { showSavePopup = false }
        )
    }

    if (showAboutSheet) {
        AboutStrataSheet(onDismiss = { showAboutSheet = false })
    }
}
