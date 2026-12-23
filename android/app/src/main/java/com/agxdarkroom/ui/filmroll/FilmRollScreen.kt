package com.agxdarkroom.ui.filmroll

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.R
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.export.JpegSrgbExporter
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.ui.components.AboutAgxSheet
import com.agxdarkroom.ui.components.OneUiIconButton
import com.agxdarkroom.ui.components.OneUiSegmentedPill
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.darkroom.DarkroomMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class LightboxViewMode { NEGATIVE, POSITIVE }

private data class RollExportProgress(
    val active: Boolean = false,
    val label: String = "",
    val progress01: Float = 0f,
    val stageLabel: String = "",
    val crystals: Long = 0L
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilmRollScreen(
    onBackToCamera: () -> Unit,
    onOpenInDarkroom: (NegativeEntity) -> Unit,
    onImportExternalDngUri: (Uri) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val scope = rememberCoroutineScope()
    val negatives by app.vaultRepository.observeNegatives().collectAsState(initial = emptyList())

    var lightboxModeName by remember { 
        mutableStateOf(if (app.preferences.filmRollShowPositive) LightboxViewMode.POSITIVE.name else LightboxViewMode.NEGATIVE.name) 
    }
    val lightboxMode = LightboxViewMode.entries.firstOrNull { it.name == lightboxModeName } ?: LightboxViewMode.NEGATIVE

    LaunchedEffect(lightboxMode) {
        app.preferences.filmRollShowPositive = (lightboxMode == LightboxViewMode.POSITIVE)
    }

    // Pinch-to-zoom grid density across 2, 3 (default), 4, and 5 columns
    var gridColumns by rememberSaveable { mutableIntStateOf(3) }

    // Swipeable detail lightbox state (null = closed; non-null = opened starting at tapped negative ID)
    var lightboxAnchorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingDeleteEntity by remember { mutableStateOf<NegativeEntity?>(null) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showPurgeDialog by remember { mutableStateOf(false) }
    var showAboutSheet by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var exportProgress by remember { mutableStateOf(RollExportProgress()) }
    var deviceLenses by remember { mutableStateOf<List<VerifiedRawLens>>(emptyList()) }

    LaunchedEffect(Unit) {
        deviceLenses = withContext(Dispatchers.Default) {
            runCatching {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                RawLensDiscovery.discoverVerifiedRawLenses(cm)
            }.getOrDefault(emptyList())
        }
    }

    val dateSections = remember(negatives) { groupNegativesByDate(negatives) }

    // Close modal cleanly if the last item gets deleted
    LaunchedEffect(negatives.size) {
        if (negatives.isEmpty() && lightboxAnchorId != null) {
            lightboxAnchorId = null
        }
    }

    fun cancelAndReturn() {
        if (exportProgress.active) {
            app.pipelineManager.cancelCurrentRender()
            exportProgress = RollExportProgress()
        }
        onBackToCamera()
    }

    BackHandler(enabled = exportProgress.active) {
        cancelAndReturn()
    }

    DisposableEffect(Unit) {
        onDispose {
            if (exportProgress.active) {
                app.pipelineManager.cancelCurrentRender()
            }
        }
    }

    val dngPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportExternalDngUri(uri)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUiTokens.CanvasBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // 52dp Clean Samsung Gallery-style Film Roll Header with 1-tap NEG / POS Toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.TopBarHeight)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_back,
                    contentDescription = "Back to Camera",
                    onClick = { cancelAndReturn() }
                )
                Column(modifier = Modifier.padding(start = 2.dp)) {
                    Text(
                        text = "Film Roll",
                        style = OneUiTokens.TitleStyle,
                        color = OneUiTokens.TextPrimary
                    )
                    val totalMb = negatives.sumOf { it.fileSizeBytes } / (1024f * 1024f)
                    Text(
                        text = "${negatives.size} · ${"%.0f".format(totalMb)} MB",
                        style = OneUiTokens.TabularCaptionStyle,
                        color = OneUiTokens.TextSecondary
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OneUiSegmentedPill(
                    options = listOf(
                        LightboxViewMode.NEGATIVE to "NEG",
                        LightboxViewMode.POSITIVE to "POS"
                    ),
                    selected = lightboxMode,
                    onSelect = { lightboxModeName = it.name },
                    useBlueAccent = false,
                    height = 32.dp
                )

                Box {
                    OneUiIconButton(
                        iconRes = R.drawable.ic_agx_more_vert,
                        contentDescription = "Roll options",
                        onClick = { showOverflowMenu = true }
                    )
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                        containerColor = OneUiTokens.TraySurface,
                        shape = OneUiTokens.CardShape
                    ) {
                        DropdownMenuItem(
                            text = { Text("Import DNG...", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary) },
                            onClick = {
                                showOverflowMenu = false
                                dngPicker.launch(arrayOf("*/*"))
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Auto-Purge Policy", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary) },
                            onClick = {
                                showOverflowMenu = false
                                showPurgeDialog = true
                            }
                        )
                        HorizontalDivider(color = OneUiTokens.Hairline)
                        DropdownMenuItem(
                            text = { Text("About Strata", style = OneUiTokens.PillStyle, color = OneUiTokens.TextSecondary) },
                            onClick = {
                                showOverflowMenu = false
                                showAboutSheet = true
                            }
                        )
                    }
                }
            }
        }

        // Live Full-Physics Monte Carlo Bath Progress Bar
        AnimatedVisibility(visible = exportProgress.active) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .clip(OneUiTokens.CardShape)
                    .background(OneUiTokens.TraySurface)
                    .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val pct = (exportProgress.progress01 * 100f).roundToInt()
                    val crystalTag = if (exportProgress.crystals > 0L) {
                        " · ${DarkroomMath.formatCrystalCount(exportProgress.crystals)}"
                    } else {
                        ""
                    }
                    Text(
                        text = "${exportProgress.label} · $pct%$crystalTag",
                        style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = OneUiTokens.TextPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Cancel",
                        style = OneUiTokens.TabularCaptionStyle,
                        color = OneUiTokens.DangerRed,
                        modifier = Modifier
                            .clickable {
                                app.pipelineManager.cancelCurrentRender()
                                exportProgress = RollExportProgress()
                                statusBanner = "Export cancelled"
                            }
                            .padding(start = 10.dp)
                    )
                }
                if (exportProgress.stageLabel.isNotBlank()) {
                    Text(
                        text = exportProgress.stageLabel,
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.TextSecondary
                    )
                }
                LinearProgressIndicator(
                    progress = { exportProgress.progress01.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = OneUiTokens.SamsungBlue,
                    trackColor = OneUiTokens.ChipInactive
                )
            }
        }

        // Status Toast Banner
        AnimatedVisibility(visible = !statusBanner.isNullOrBlank() && !exportProgress.active) {
            statusBanner?.let { msg ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clip(OneUiTokens.CardShape)
                        .background(OneUiTokens.TraySurface)
                        .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
                        .clickable { statusBanner = null }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = msg,
                        style = OneUiTokens.TabularCaptionStyle,
                        color = OneUiTokens.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "Dismiss",
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.TextSecondary
                    )
                }
            }
        }

        if (negatives.isEmpty()) {
            FilmRollEmptyState(
                onOpenCamera = { cancelAndReturn() },
                onImportDng = { dngPicker.launch(arrayOf("*/*")) }
            )
        } else {
            FilmRollDateGrid(
                dateSections = dateSections,
                gridColumns = gridColumns,
                onGridColumnsChange = { gridColumns = it },
                lightboxMode = lightboxMode,
                onSelectNegative = { lightboxAnchorId = it }
            )
        }
    }

    // Swipeable Detail Lightbox Modal Sheet (HorizontalPager over full negatives list!)
    val openAnchor = lightboxAnchorId
    if (openAnchor != null && negatives.isNotEmpty()) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val initialPage = remember(openAnchor) {
            negatives.indexOfFirst { it.id == openAnchor }.coerceAtLeast(0)
        }
        val pagerState = rememberPagerState(
            initialPage = initialPage.coerceIn(0, (negatives.size - 1).coerceAtLeast(0)),
            pageCount = { negatives.size }
        )
        val currentPageEntity = negatives.getOrNull(pagerState.currentPage.coerceIn(0, negatives.lastIndex))

        if (currentPageEntity != null) {
            ModalBottomSheet(
                onDismissRequest = { lightboxAnchorId = null },
                sheetState = sheetState,
                containerColor = OneUiTokens.TraySurface,
                shape = OneUiTokens.TopSheetShape
            ) {
                SwipeableFilmLightboxSheet(
                    negatives = negatives,
                    pagerState = pagerState,
                    currentEntity = currentPageEntity,
                    deviceLenses = deviceLenses,
                    lightboxMode = lightboxMode,
                    isBusy = exportProgress.active,
                    onToggleLightboxMode = {
                        lightboxModeName = if (lightboxMode == LightboxViewMode.NEGATIVE) {
                            LightboxViewMode.POSITIVE.name
                        } else {
                            LightboxViewMode.NEGATIVE.name
                        }
                    },
                    onEditInDarkroom = { target ->
                        lightboxAnchorId = null
                        onOpenInDarkroom(target)
                    },
                    onQuickSaveHybrid = { target ->
                        lightboxAnchorId = null
                        scope.launch {
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Quick Save (Hybrid 8b P3)",
                                progress01 = 0.5f,
                                stageLabel = "Rendering Display P3 HEIC..."
                            )
                            val outcome = withContext(Dispatchers.IO) {
                                app.vaultRepository.quickSaveHybridToGallery(
                                    entity = target,
                                    pipeline = app.pipelineManager,
                                    bitDepthMode = HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3
                                )
                            }
                            exportProgress = RollExportProgress()
                            statusBanner = if (outcome.ok) {
                                "Saved to Gallery (8b P3 HEIC) · ${outcome.byteSize / 1024} KB"
                            } else {
                                "Quick Save failed: ${outcome.error}"
                            }
                        }
                    },
                    onDevelopMonteCarlo = { target ->
                        lightboxAnchorId = null
                        scope.launch {
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Full Physics MC (8b P3)",
                                progress01 = 0.02f,
                                stageLabel = "Initializing Full-Res MC…"
                            )
                            val progressCb = DevelopmentPassCallback { update ->
                                exportProgress = RollExportProgress(
                                    active = true,
                                    label = "Full Physics MC (8b P3)",
                                    progress01 = update.progress01,
                                    stageLabel = update.stageLabel,
                                    crystals = update.cumulativeCrystals
                                )
                            }
                            val outcome = withContext(Dispatchers.IO) {
                                app.vaultRepository.developMonteCarloToGallery(
                                    entity = target,
                                    pipeline = app.pipelineManager,
                                    bitDepthMode = HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3,
                                    onProgress = progressCb
                                )
                            }
                            exportProgress = RollExportProgress()
                            statusBanner = if (outcome.ok) {
                                "Developed Full Physics 8b P3 HEIC · ${outcome.byteSize / 1024} KB"
                            } else {
                                "Monte Carlo export failed: ${outcome.error}"
                            }
                        }
                    },
                    onShareJpeg = { target ->
                        lightboxAnchorId = null
                        scope.launch {
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Share 8b sRGB JPEG",
                                progress01 = 0.5f,
                                stageLabel = "Encoding libjpeg-turbo sRGB..."
                            )
                            val outcome = withContext(Dispatchers.IO) {
                                app.vaultRepository.exportShareJpegFromRoll(
                                    entity = target,
                                    pipeline = app.pipelineManager,
                                    emulsionOverride = EmulsionMode.HYBRID
                                )
                            }
                            exportProgress = RollExportProgress()
                            if (outcome.ok && outcome.uri != null) {
                                val stock = FilmStock.fromId(target.stockId)
                                val intent = JpegSrgbExporter.buildShareIntent(outcome.uri, stock.displayName)
                                context.startActivity(Intent.createChooser(intent, "Share sRGB JPEG"))
                                statusBanner = "Shared ${outcome.displayName}"
                            } else {
                                statusBanner = "Share failed: ${outcome.error}"
                            }
                        }
                    },
                    onTogglePin = { target ->
                        scope.launch(Dispatchers.IO) {
                            app.vaultRepository.togglePin(target.id, target.isPinned)
                        }
                    },
                    onRequestDelete = { target ->
                        pendingDeleteEntity = target
                    }
                )
            }
        }
    }

    // Delete Confirmation Dialog (handles safe deletion even while lightbox pager is open!)
    val deleteTarget = pendingDeleteEntity
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteEntity = null },
            containerColor = OneUiTokens.TraySurface,
            shape = OneUiTokens.TrayShape,
            title = {
                Text("Delete RAW Negative?", style = OneUiTokens.TitleStyle, color = OneUiTokens.TextPrimary)
            },
            text = {
                Text(
                    "This removes the private 16-bit DNG from Film Roll. Any photos already saved to Gallery remain untouched.",
                    style = OneUiTokens.BarLabelStyle.copy(fontSize = 13.sp),
                    color = OneUiTokens.TextSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteEntity = null
                        if (negatives.size <= 1) {
                            lightboxAnchorId = null
                        }
                        scope.launch(Dispatchers.IO) {
                            app.vaultRepository.deleteNegative(deleteTarget)
                        }
                        statusBanner = "Negative deleted from Film Roll"
                    }
                ) {
                    Text("Delete", color = OneUiTokens.DangerRed, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteEntity = null }) {
                    Text("Cancel", color = OneUiTokens.TextSecondary)
                }
            }
        )
    }

    if (showPurgeDialog) {
        FilmRollPurgeDialog(
            initial = app.preferences.purgePolicy,
            onDismiss = { showPurgeDialog = false },
            onSave = { policy ->
                app.preferences.purgePolicy = policy
                showPurgeDialog = false
                statusBanner = "Auto-Purge: ${if (policy.autoPurgeDays == 0) "Off" else "${policy.autoPurgeDays}d"} · Cap ${policy.maxStorageCapMb} MB"
            },
            onRunNow = { policy ->
                app.preferences.purgePolicy = policy
                showPurgeDialog = false
                scope.launch {
                    val removed = withContext(Dispatchers.IO) { app.vaultRepository.runAutoPurgeNow() }
                    statusBanner = "Purged $removed unpinned DNG(s); Gallery exports preserved"
                }
            }
        )
    }

    if (showAboutSheet) {
        AboutAgxSheet(onDismiss = { showAboutSheet = false })
    }
}
