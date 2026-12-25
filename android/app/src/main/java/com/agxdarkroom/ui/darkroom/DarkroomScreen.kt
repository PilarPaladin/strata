package com.agxdarkroom.ui.darkroom

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.ui.components.AboutAgxSheet
import com.agxdarkroom.ui.components.EngineInfoSheet
import com.agxdarkroom.ui.components.OneUiIconButton
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.OneUiToolTray

@Composable
fun DarkroomScreen(
    viewModel: DarkroomViewModel,
    onBack: () -> Unit,
    onOpenMicroscope: (initialU: Float, initialV: Float) -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val controls = uiState.controls

    // Open clean photo-first Positive canvas (no auto-selected tray clutter)
    var activeTabName by rememberSaveable { mutableStateOf<String?>(null) }
    val activeTab = activeTabName?.let { name -> DarkroomToolTab.entries.firstOrNull { it.name == name } }

    var showTelemetryCard by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }
    var showInfoMenu by remember { mutableStateOf(false) }
    var showEngineInfoSheet by remember { mutableStateOf(false) }
    var showAboutSheet by remember { mutableStateOf(false) }
    var externalZoomTarget by remember { mutableStateOf<Float?>(null) }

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUiTokens.CanvasBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Minimal 52dp One UI Top Bar (NO stock/lens clutter pill, NO X-Ray icon!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.TopBarHeight)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OneUiIconButton(
                iconRes = R.drawable.ic_agx_back,
                contentDescription = "Back",
                onClick = {
                    viewModel.flushRecipeToRoom(regenerateThumbnails = true)
                    onBack()
                }
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_split,
                    contentDescription = "Split-Screen Wipe",
                    active = controls.splitScreenEnabled,
                    onClick = { viewModel.toggleSplitScreen(!controls.splitScreenEnabled) }
                )

                Box {
                    OneUiIconButton(
                        iconRes = R.drawable.ic_agx_more_vert,
                        contentDescription = "Engine Info and About",
                        active = showInfoMenu,
                        onClick = { showInfoMenu = true }
                    )
                    DropdownMenu(
                        expanded = showInfoMenu,
                        onDismissRequest = { showInfoMenu = false },
                        containerColor = OneUiTokens.TraySurface,
                        shape = OneUiTokens.CardShape
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text("Engine Info", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary)
                            },
                            onClick = {
                                showInfoMenu = false
                                showEngineInfoSheet = true
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text("Import DNG...", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary)
                            },
                            onClick = {
                                showInfoMenu = false
                                dngPicker.launch(arrayOf("*/*"))
                            }
                        )
                        HorizontalDivider(color = OneUiTokens.Hairline)
                        DropdownMenuItem(
                            text = {
                                Text("About Strata", style = OneUiTokens.PillStyle, color = OneUiTokens.TextSecondary)
                            },
                            onClick = {
                                showInfoMenu = false
                                showAboutSheet = true
                            }
                        )
                    }
                }

                Box {
                    OneUiIconButton(
                        iconRes = R.drawable.ic_agx_export,
                        contentDescription = "Export",
                        active = showExportMenu,
                        enabled = uiState.metadata != null && !uiState.isExporting,
                        onClick = { showExportMenu = true }
                    )
                    DropdownMenu(
                        expanded = showExportMenu,
                        onDismissRequest = { showExportMenu = false },
                        containerColor = OneUiTokens.TraySurface,
                        shape = OneUiTokens.CardShape
                    ) {
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        "8b P3 HEIC (Gallery Zoom)",
                                        style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                                        color = OneUiTokens.TextPrimary
                                    )
                                    Text(
                                        "Default · Full 1:1 Samsung Gallery pinch-to-zoom",
                                        style = OneUiTokens.BarLabelStyle,
                                        color = OneUiTokens.TextSecondary
                                    )
                                }
                            },
                            onClick = {
                                showExportMenu = false
                                viewModel.exportHeicP3(HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3)
                            }
                        )
                        HorizontalDivider(color = OneUiTokens.Hairline)
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        "10b P3 HEIC (Archival)",
                                        style = OneUiTokens.PillStyle,
                                        color = OneUiTokens.TextPrimary
                                    )
                                    Text(
                                        "Main10 P010 · Lightroom / Desktop / Google Photos",
                                        style = OneUiTokens.BarLabelStyle,
                                        color = OneUiTokens.TextSecondary
                                    )
                                }
                            },
                            onClick = {
                                showExportMenu = false
                                viewModel.exportHeicP3(HeicBitDepthMode.ARCHIVAL_10BIT_P3)
                            }
                        )
                        HorizontalDivider(color = OneUiTokens.Hairline)
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "8b sRGB JPEG (Save)",
                                    style = OneUiTokens.PillStyle,
                                    color = OneUiTokens.TextPrimary
                                )
                            },
                            onClick = {
                                showExportMenu = false
                                viewModel.exportJpegSrgb(shareAfter = false)
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "8b sRGB JPEG (Share)",
                                    style = OneUiTokens.PillStyle,
                                    color = OneUiTokens.SamsungBlue
                                )
                            },
                            onClick = {
                                showExportMenu = false
                                viewModel.exportJpegSrgb(shareAfter = true)
                            }
                        )
                    }
                }
            }
        }

        // Photo-First OLED Canvas (Positive default + 1-tap NEG/POS pill + pinch-to-Microscope + Re-develop MC pill!)
        DarkroomCanvas(
            uiState = uiState,
            externalZoomTarget = externalZoomTarget,
            onExternalZoomConsumed = { externalZoomTarget = null },
            showTelemetryCard = showTelemetryCard,
            onToggleTelemetryCard = {
                val next = !showTelemetryCard
                if (next) viewModel.refreshDeviceHealthTelemetry()
                showTelemetryCard = next
            },
            onToggleNegativePositive = { viewModel.toggleNegativePositive() },
            onRedevelopFullResMc = { viewModel.redevelopFullResMc() },
            onUpdateSplitPosition = { viewModel.updateSplitPosition(it) },
            onPinchIntoMicroscope = { u, v ->
                viewModel.prepareForMicroscope()
                onOpenMicroscope(u, v)
            },
            onRequestNeutralCompare = { viewModel.ensureNeutralCompareBitmap() },
            onImportDngClick = { dngPicker.launch(arrayOf("*/*")) },
            onLoadSyntheticClick = { viewModel.loadSyntheticCalibrationChart() },
            onDismissStatusBanner = { viewModel.dismissStatusBanner() },
            modifier = Modifier.weight(1f)
        )

        // Single Compact One UI Tray with smooth AnimatedContent + animateContentSize
        OneUiToolTray(
            visible = activeTab != null,
            modifier = Modifier.animateContentSize(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)
            )
        ) {
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
                label = "darkroomTraySwap"
            ) { tab ->
                when (tab) {
                    DarkroomToolTab.PHYSICS -> PhysicsTrayContent(
                        controls = controls,
                        telemetry = uiState.telemetry,
                        bathStatus = uiState.bathStatus,
                        mcNeedsRedevelop = uiState.mcNeedsRedevelop,
                        hasFullResMcCache = uiState.hasFullResMcCache,
                        showTelemetryCard = showTelemetryCard,
                        onSelectEmulsionMode = { viewModel.selectEmulsionMode(it) },
                        onPushPullChange = { viewModel.updatePushPullStops(it) },
                        onBleachBypassChange = { viewModel.updateBleachBypass(it) },
                        onToggleTelemetryCard = {
                            val next = !showTelemetryCard
                            if (next) viewModel.refreshDeviceHealthTelemetry()
                            showTelemetryCard = next
                        },
                        onOpenEngineInfo = { showEngineInfoSheet = true }
                    )

                    DarkroomToolTab.STOCKS_OPTICS -> StocksOpticsTrayContent(
                        controls = controls,
                        baseEquivMm = uiState.baseEquivMm,
                        captureDate = uiState.captureDate,
                        onSelectStock = { viewModel.selectStock(it) },
                        onSelectLens = { viewModel.selectLensProfile(it) },
                        onEnableAutoPair = { viewModel.enableAutoPairLens() },
                        onOpticalStopChange = { viewModel.updateOpticalStop(it) },
                        onHalationChange = { v -> viewModel.updateControls { it.copy(halationStrength = v) } },
                        onGrainChange = { v -> viewModel.updateControls { it.copy(grainStrength = v) } },
                        onSelectCropFactor = { viewModel.selectCropFactor(it) },
                        onSelectAspectRatio = { viewModel.selectAspectRatio(it) },
                        onSelectDateStampMode = { viewModel.selectDateStampMode(it) },
                        onSelectDateStampFormat = { viewModel.selectDateStampFormat(it) },
                        onDateStampCustomYearChange = { viewModel.updateDateStampCustomYear(it) }
                    )

                    DarkroomToolTab.COLOR_LIGHT -> ColorLightTrayContent(
                        controls = controls,
                        onSelectWbMode = { viewModel.selectWbMode(it) },
                        onExposureChange = { ev -> viewModel.updateControls { it.copy(exposureEv = ev) } },
                        onBlackPointChange = { bp -> viewModel.updateBlackPoint(bp) },
                        onTempChange = { v -> viewModel.updateControls { it.copy(tempShiftK = v) } },
                        onTintChange = { v -> viewModel.updateControls { it.copy(tintShift = v) } },
                        onEnlargerCChange = { v -> viewModel.updateEnlargerFiltration { it.copy(enlargerC = v) } },
                        onEnlargerMChange = { v -> viewModel.updateEnlargerFiltration { it.copy(enlargerM = v) } },
                        onEnlargerYChange = { v -> viewModel.updateEnlargerFiltration { it.copy(enlargerY = v) } }
                    )

                    DarkroomToolTab.MICROSCOPE -> MicroscopeTrayContent(
                        hasLoadedNegative = uiState.metadata != null,
                        onSelectZoomPreset = { externalZoomTarget = it },
                        onOpenMicroscope = {
                            viewModel.prepareForMicroscope()
                            onOpenMicroscope(0.5f, 0.5f)
                        }
                    )

                    null -> Unit
                }
            }
        }

        // Exact 4-Item Borderless 64dp Bottom One UI Nav Bar on pure OLED black
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.BottomToolBarHeight)
                .background(OneUiTokens.CanvasBlack)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_physics,
                label = DarkroomToolTab.PHYSICS.label,
                selected = activeTab == DarkroomToolTab.PHYSICS,
                onClick = {
                    activeTabName = if (activeTab == DarkroomToolTab.PHYSICS) null else DarkroomToolTab.PHYSICS.name
                }
            )
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_stocks,
                label = DarkroomToolTab.STOCKS_OPTICS.label,
                selected = activeTab == DarkroomToolTab.STOCKS_OPTICS,
                onClick = {
                    activeTabName = if (activeTab == DarkroomToolTab.STOCKS_OPTICS) null else DarkroomToolTab.STOCKS_OPTICS.name
                }
            )
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_color,
                label = DarkroomToolTab.COLOR_LIGHT.label,
                selected = activeTab == DarkroomToolTab.COLOR_LIGHT,
                onClick = {
                    activeTabName = if (activeTab == DarkroomToolTab.COLOR_LIGHT) null else DarkroomToolTab.COLOR_LIGHT.name
                }
            )
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_microscope,
                label = DarkroomToolTab.MICROSCOPE.label,
                selected = activeTab == DarkroomToolTab.MICROSCOPE,
                onClick = {
                    activeTabName = if (activeTab == DarkroomToolTab.MICROSCOPE) null else DarkroomToolTab.MICROSCOPE.name
                }
            )
        }
    }

    if (showEngineInfoSheet) {
        EngineInfoSheet(onDismiss = { showEngineInfoSheet = false })
    }
    if (showAboutSheet) {
        AboutAgxSheet(onDismiss = { showAboutSheet = false })
    }
}

@Composable
private fun DarkroomToolBarItem(
    @DrawableRes iconRes: Int,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val tint by animateColorAsState(
        targetValue = if (selected) OneUiTokens.SamsungBlue else OneUiTokens.TextSecondary,
        animationSpec = tween(160),
        label = "toolBarTint"
    )
    Column(
        modifier = Modifier
            .clip(OneUiTokens.CardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(OneUiTokens.IconSize)
        )
        Text(
            text = label,
            style = OneUiTokens.BarLabelStyle.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = tint,
            maxLines = 1
        )
    }
}
