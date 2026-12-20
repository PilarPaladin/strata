package com.agxdarkroom.ui.darkroom

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.nativebridge.XRayStage
import com.agxdarkroom.ui.components.OneUiIconButton
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.OneUiToolTray

@Composable
fun DarkroomScreen(
    viewModel: DarkroomViewModel,
    onBack: () -> Unit,
    onOpenMicroscope: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val controls = uiState.controls

    var activeTab by remember { mutableStateOf<DarkroomToolTab?>(DarkroomToolTab.STOCKS) }
    var showTelemetryCard by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }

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
        // 52dp Minimal One UI Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.TopBarHeight)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_back,
                    contentDescription = "Back",
                    onClick = {
                        viewModel.flushRecipeToRoom(regenerateThumbnails = true)
                        onBack()
                    }
                )
                Column(
                    modifier = Modifier
                        .clip(OneUiTokens.PillShape)
                        .clickable { dngPicker.launch(arrayOf("*/*")) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = controls.stock.shortName,
                        style = OneUiTokens.ReadoutStyle,
                        color = OneUiTokens.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = uiState.loadedFileName,
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_split,
                    contentDescription = "Split-Screen Wipe",
                    active = controls.splitScreenEnabled,
                    onClick = { viewModel.toggleSplitScreen(!controls.splitScreenEnabled) }
                )
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_xray,
                    contentDescription = "Pipeline X-Ray",
                    active = controls.xrayStage != XRayStage.FINAL,
                    onClick = { viewModel.cycleXRayStage() }
                )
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

        // Photo-First OLED Canvas (~72% height when tray open, ~86% when collapsed)
        DarkroomCanvas(
            uiState = uiState,
            showTelemetryCard = showTelemetryCard,
            onToggleTelemetryCard = { showTelemetryCard = !showTelemetryCard },
            onUpdateZoomPan = { z, x, y -> viewModel.updateZoomAndPan(z, x, y) },
            onResetZoom = { viewModel.resetZoom() },
            onUpdateSplitPosition = { viewModel.updateSplitPosition(it) },
            onImportDngClick = { dngPicker.launch(arrayOf("*/*")) },
            onLoadSyntheticClick = { viewModel.loadSyntheticCalibrationChart() },
            onDismissStatusBanner = { viewModel.dismissStatusBanner() },
            modifier = Modifier.weight(1f)
        )

        // Single Compact One UI Tray (116-128dp, ONE open at a time)
        OneUiToolTray(visible = activeTab != null) {
            when (activeTab) {
                DarkroomToolTab.STOCKS -> StocksTrayContent(
                    selectedStock = controls.stock,
                    onSelectStock = { viewModel.selectStock(it) }
                )

                DarkroomToolTab.LIGHT -> LightTrayContent(
                    exposureEv = controls.exposureEv,
                    onExposureChange = { ev ->
                        viewModel.updateControls { it.copy(exposureEv = ev) }
                    }
                )

                DarkroomToolTab.COLOR -> ColorTrayContent(
                    controls = controls,
                    onSelectWbMode = { viewModel.selectWbMode(it) },
                    onTempChange = { v -> viewModel.updateControls { it.copy(tempShiftK = v) } },
                    onTintChange = { v -> viewModel.updateControls { it.copy(tintShift = v) } },
                    onEnlargerCChange = { v -> viewModel.updateControls { it.copy(enlargerC = v) } },
                    onEnlargerMChange = { v -> viewModel.updateControls { it.copy(enlargerM = v) } },
                    onEnlargerYChange = { v -> viewModel.updateControls { it.copy(enlargerY = v) } }
                )

                DarkroomToolTab.OPTICS -> OpticsTrayContent(
                    controls = controls,
                    onSelectLens = { viewModel.selectLensProfile(it) },
                    onEnableAutoPair = { viewModel.enableAutoPairLens() },
                    onOpticalStopChange = { viewModel.updateOpticalStop(it) },
                    onHalationChange = { v -> viewModel.updateControls { it.copy(halationStrength = v) } },
                    onGrainChange = { v -> viewModel.updateControls { it.copy(grainStrength = v) } },
                    onSelectCropFactor = { viewModel.selectCropFactor(it) }
                )

                DarkroomToolTab.PHYSICS -> PhysicsTrayContent(
                    controls = controls,
                    showTelemetryCard = showTelemetryCard,
                    hasLoadedNegative = uiState.metadata != null,
                    onSelectEmulsionMode = { viewModel.selectEmulsionMode(it) },
                    onSelectXRayStage = { viewModel.selectXRayStage(it) },
                    onToggleTelemetryCard = { showTelemetryCard = !showTelemetryCard },
                    onOpenMicroscope = onOpenMicroscope
                )

                null -> Unit
            }
        }

        // Single 64dp Bottom One UI Tool Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.BottomToolBarHeight)
                .background(OneUiTokens.CanvasBlack)
                .border(0.5.dp, OneUiTokens.Hairline)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_stocks,
                label = DarkroomToolTab.STOCKS.label,
                selected = activeTab == DarkroomToolTab.STOCKS,
                onClick = {
                    activeTab = if (activeTab == DarkroomToolTab.STOCKS) null else DarkroomToolTab.STOCKS
                }
            )
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_light,
                label = DarkroomToolTab.LIGHT.label,
                selected = activeTab == DarkroomToolTab.LIGHT,
                onClick = {
                    activeTab = if (activeTab == DarkroomToolTab.LIGHT) null else DarkroomToolTab.LIGHT
                }
            )
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_color,
                label = DarkroomToolTab.COLOR.label,
                selected = activeTab == DarkroomToolTab.COLOR,
                onClick = {
                    activeTab = if (activeTab == DarkroomToolTab.COLOR) null else DarkroomToolTab.COLOR
                }
            )
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_optics_lens,
                label = DarkroomToolTab.OPTICS.label,
                selected = activeTab == DarkroomToolTab.OPTICS,
                onClick = {
                    activeTab = if (activeTab == DarkroomToolTab.OPTICS) null else DarkroomToolTab.OPTICS
                }
            )
            DarkroomToolBarItem(
                iconRes = R.drawable.ic_agx_physics,
                label = DarkroomToolTab.PHYSICS.label,
                selected = activeTab == DarkroomToolTab.PHYSICS,
                onClick = {
                    activeTab = if (activeTab == DarkroomToolTab.PHYSICS) null else DarkroomToolTab.PHYSICS
                }
            )
        }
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
        label = "toolBarTint"
    )
    Column(
        modifier = Modifier
            .clip(OneUiTokens.CardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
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
            color = tint
        )
    }
}
