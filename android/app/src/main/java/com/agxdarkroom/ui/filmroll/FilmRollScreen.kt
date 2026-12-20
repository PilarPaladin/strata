package com.agxdarkroom.ui.filmroll

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.R
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.PurgePolicySettings
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.export.JpegSrgbExporter
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.ui.components.OneUiIconButton
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiSegmentedPill
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.darkroom.DarkroomMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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

    var lightboxMode by remember { mutableStateOf(LightboxViewMode.NEGATIVE) }
    var selectedEntityId by remember { mutableStateOf<Long?>(null) }
    var pendingDeleteEntity by remember { mutableStateOf<NegativeEntity?>(null) }
    var showPurgeDialog by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var exportProgress by remember { mutableStateOf(RollExportProgress()) }

    val selectedEntity = remember(negatives, selectedEntityId) {
        selectedEntityId?.let { id -> negatives.firstOrNull { it.id == id } }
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
        // 52dp One UI Film Roll Header with 1-tap NEG / POS Lightbox Toggle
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
                    onClick = onBackToCamera
                )
                Column(modifier = Modifier.padding(start = 2.dp)) {
                    Text(
                        text = "Film Roll",
                        style = OneUiTokens.TitleStyle,
                        color = OneUiTokens.TextPrimary
                    )
                    val totalMb = negatives.sumOf { it.fileSizeBytes } / (1024f * 1024f)
                    Text(
                        text = "${negatives.size} frames · ${"%.1f".format(totalMb)} MB",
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
                    onSelect = { lightboxMode = it },
                    useBlueAccent = false,
                    height = 32.dp
                )
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_manual_controls,
                    contentDescription = "Roll Storage Policy",
                    onClick = { showPurgeDialog = true }
                )
            }
        }

        // Live Full-Physics Monte Carlo Bath Progress Bar (when exporting directly from Film Roll)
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
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_agx_film_roll),
                        contentDescription = null,
                        tint = OneUiTokens.TickMuted,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = "Your Film Roll is empty",
                        style = OneUiTokens.ReadoutStyle,
                        color = OneUiTokens.TextPrimary
                    )
                    Text(
                        text = "Capture 16-bit linear RAW frames in Camera or import a DNG negative.",
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.TextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OneUiPill(
                            label = "Open Camera",
                            selected = true,
                            onClick = onBackToCamera,
                            useBlueAccent = true
                        )
                        OneUiPill(
                            label = "Import DNG",
                            selected = false,
                            onClick = { dngPicker.launch(arrayOf("*/*")) }
                        )
                    }
                }
            }
        } else {
            // Lightbox Contact Sheet Grid
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(negatives, key = { _, item -> item.id }) { index, neg ->
                    val frameNumber = negatives.size - index
                    FilmFrameContactCard(
                        entity = neg,
                        frameNumber = frameNumber,
                        lightboxMode = lightboxMode,
                        onTapFrame = { selectedEntityId = neg.id },
                        onDirectDarkroom = { onOpenInDarkroom(neg) }
                    )
                }
            }
        }
    }

    // Lightbox Quick-Action Modal Bottom Sheet on Tap
    val sheetEntity = selectedEntity
    if (sheetEntity != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { selectedEntityId = null },
            sheetState = sheetState,
            containerColor = OneUiTokens.TraySurface,
            shape = OneUiTokens.TopSheetShape
        ) {
            FilmFrameLightboxSheet(
                entity = sheetEntity,
                lightboxMode = lightboxMode,
                isBusy = exportProgress.active,
                onToggleLightboxMode = {
                    lightboxMode = if (lightboxMode == LightboxViewMode.NEGATIVE) {
                        LightboxViewMode.POSITIVE
                    } else {
                        LightboxViewMode.NEGATIVE
                    }
                },
                onEditInDarkroom = {
                    selectedEntityId = null
                    onOpenInDarkroom(sheetEntity)
                },
                onQuickSaveHybrid = {
                    selectedEntityId = null
                    scope.launch {
                        exportProgress = RollExportProgress(
                            active = true,
                            label = "Quick Save (Hybrid 8b P3)",
                            progress01 = 0.5f,
                            stageLabel = "Rendering Display P3 HEIC..."
                        )
                        val outcome = withContext(Dispatchers.IO) {
                            app.vaultRepository.quickSaveHybridToGallery(
                                entity = sheetEntity,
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
                onDevelopMonteCarlo = {
                    selectedEntityId = null
                    scope.launch {
                        exportProgress = RollExportProgress(
                            active = true,
                            label = "Full Physics MC (8b P3)",
                            progress01 = 0.02f,
                            stageLabel = "Initializing 3-stratum emulsion bath..."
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
                                entity = sheetEntity,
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
                onShareJpeg = {
                    selectedEntityId = null
                    scope.launch {
                        exportProgress = RollExportProgress(
                            active = true,
                            label = "Share 8b sRGB JPEG",
                            progress01 = 0.5f,
                            stageLabel = "Encoding libjpeg-turbo sRGB..."
                        )
                        val outcome = withContext(Dispatchers.IO) {
                            app.vaultRepository.exportShareJpegFromRoll(
                                entity = sheetEntity,
                                pipeline = app.pipelineManager,
                                emulsionOverride = EmulsionMode.HYBRID
                            )
                        }
                        exportProgress = RollExportProgress()
                        if (outcome.ok && outcome.uri != null) {
                            val stock = FilmStock.fromId(sheetEntity.stockId)
                            val intent = JpegSrgbExporter.buildShareIntent(outcome.uri, stock.displayName)
                            context.startActivity(Intent.createChooser(intent, "Share sRGB JPEG"))
                            statusBanner = "Shared ${outcome.displayName}"
                        } else {
                            statusBanner = "Share failed: ${outcome.error}"
                        }
                    }
                },
                onTogglePin = {
                    scope.launch(Dispatchers.IO) {
                        app.vaultRepository.togglePin(sheetEntity.id, sheetEntity.isPinned)
                    }
                },
                onRequestDelete = {
                    selectedEntityId = null
                    pendingDeleteEntity = sheetEntity
                }
            )
        }
    }

    // Delete Confirmation Dialog
    val deleteTarget = pendingDeleteEntity
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteEntity = null },
            containerColor = OneUiTokens.TraySurface,
            shape = OneUiTokens.TrayShape,
            title = {
                Text(
                    "Delete RAW Negative?",
                    style = OneUiTokens.TitleStyle,
                    color = OneUiTokens.TextPrimary
                )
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

    // Auto-Purge Policy Dialog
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
}

@Composable
private fun rememberDecodedThumb(
    entity: NegativeEntity,
    mode: LightboxViewMode
): Pair<Bitmap?, Boolean> {
    val primaryPath = when (mode) {
        LightboxViewMode.NEGATIVE -> entity.negativeThumbPath
        LightboxViewMode.POSITIVE -> entity.positiveThumbPath ?: entity.thumbnailPath
    }
    val fallbackPath = when (mode) {
        LightboxViewMode.NEGATIVE -> entity.positiveThumbPath ?: entity.thumbnailPath
        LightboxViewMode.POSITIVE -> entity.negativeThumbPath
    }
    val resolvedPath = remember(primaryPath, fallbackPath) {
        when {
            !primaryPath.isNullOrBlank() && File(primaryPath).exists() -> primaryPath to true
            !fallbackPath.isNullOrBlank() && File(fallbackPath).exists() -> fallbackPath to false
            else -> null to false
        }
    }
    val bmp by produceState<Bitmap?>(initialValue = null, resolvedPath.first) {
        value = withContext(Dispatchers.IO) {
            resolvedPath.first?.let { path ->
                runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
            }
        }
    }
    return bmp to resolvedPath.second
}

@Composable
private fun FilmFrameContactCard(
    entity: NegativeEntity,
    frameNumber: Int,
    lightboxMode: LightboxViewMode,
    onTapFrame: () -> Unit,
    onDirectDarkroom: () -> Unit
) {
    val stock = FilmStock.fromId(entity.stockId)
    val (thumbBmp, isExactMode) = rememberDecodedThumb(entity, lightboxMode)

    Column(
        modifier = Modifier
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.TraySurface)
            .border(
                width = 1.dp,
                color = if (entity.isPinned) OneUiTokens.SamsungBlue else OneUiTokens.Hairline,
                shape = OneUiTokens.CardShape
            )
            .clickable(onClick = onTapFrame)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Film strip sprocket header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "#%02d · %s".format(frameNumber, stock.shortName.uppercase()),
                style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                color = OneUiTokens.FilmAmber,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (entity.isPinned) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_pin),
                    contentDescription = "Pinned",
                    tint = OneUiTokens.SamsungBlue,
                    modifier = Modifier.size(13.dp)
                )
            }
        }

        // Physical negative / positive lightbox preview (10dp rounded)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(OneUiTokens.ThumbShape)
                .background(OneUiTokens.CanvasBlack),
            contentAlignment = Alignment.Center
        ) {
            if (thumbBmp != null) {
                Image(
                    bitmap = thumbBmp.asImageBitmap(),
                    contentDescription = stock.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = "Developing…",
                    style = OneUiTokens.BarLabelStyle,
                    color = OneUiTokens.TextSecondary
                )
            }

            // Film emulsion badge
            val modeBadge = when {
                lightboxMode == LightboxViewMode.POSITIVE -> "POS"
                !isExactMode && thumbBmp != null -> "POS"
                stock.isMonochrome -> "B&W NEG"
                stock.isSlide -> "E-6 SLIDE"
                else -> "C-41 NEG"
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(OneUiTokens.PillShape)
                    .background(OneUiTokens.CanvasBlack.copy(alpha = 0.72f))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = modeBadge,
                    style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.SemiBold),
                    color = if (lightboxMode == LightboxViewMode.NEGATIVE) OneUiTokens.FilmAmber else OneUiTokens.TextPrimary
                )
            }

            if (entity.autoDevelopStatus == NegativeEntity.STATUS_DEVELOPED) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(OneUiTokens.PillShape)
                        .background(OneUiTokens.SamsungBlue.copy(alpha = 0.9f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "SAVED",
                        style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                        color = OneUiTokens.TextPrimary
                    )
                }
            }
        }

        // Metadata footer + 1-tap Darkroom shortcut
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val focalTag = FocalLengthPreset.formatEquivMm(entity.cropFactor)
            val sizeMb = (entity.fileSizeBytes / (1024f * 1024f))
            Text(
                text = "$focalTag · ${"%.1f".format(sizeMb)} MB",
                style = OneUiTokens.TabularCaptionStyle,
                color = OneUiTokens.TextSecondary
            )
            Box(
                modifier = Modifier
                    .clip(OneUiTokens.PillShape)
                    .background(OneUiTokens.ChipInactive)
                    .clickable(onClick = onDirectDarkroom)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Darkroom",
                    style = OneUiTokens.BarLabelStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = OneUiTokens.TextPrimary
                )
            }
        }
    }
}

@Composable
private fun FilmFrameLightboxSheet(
    entity: NegativeEntity,
    lightboxMode: LightboxViewMode,
    isBusy: Boolean,
    onToggleLightboxMode: () -> Unit,
    onEditInDarkroom: () -> Unit,
    onQuickSaveHybrid: () -> Unit,
    onDevelopMonteCarlo: () -> Unit,
    onShareJpeg: () -> Unit,
    onTogglePin: () -> Unit,
    onRequestDelete: () -> Unit
) {
    val stock = FilmStock.fromId(entity.stockId)
    val (thumbBmp, _) = rememberDecodedThumb(entity, lightboxMode)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = OneUiTokens.SidePadding)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Sheet header with stock info & NEG/POS flip button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stock.displayName,
                    style = OneUiTokens.TitleStyle,
                    color = OneUiTokens.TextPrimary
                )
                val focalTag = FocalLengthPreset.formatEquivMm(entity.cropFactor)
                val evTag = if (kotlin.math.abs(entity.exposureEv) > 0.04f) {
                    " · %+.1f EV".format(entity.exposureEv)
                } else {
                    ""
                }
                Text(
                    text = "${entity.width}×${entity.height} · $focalTag$evTag · ISO ${entity.iso.takeIf { it > 0 } ?: stock.iso}",
                    style = OneUiTokens.TabularCaptionStyle,
                    color = OneUiTokens.TextSecondary
                )
            }
            OneUiPill(
                label = if (lightboxMode == LightboxViewMode.NEGATIVE) "NEG" else "POS",
                selected = true,
                onClick = onToggleLightboxMode,
                iconRes = R.drawable.ic_agx_negative_toggle,
                height = 34.dp
            )
        }

        // Large Lightbox Frame Preview
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(OneUiTokens.CardShape)
                .background(OneUiTokens.CanvasBlack),
            contentAlignment = Alignment.Center
        ) {
            if (thumbBmp != null) {
                Image(
                    bitmap = thumbBmp.asImageBitmap(),
                    contentDescription = stock.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = "Rendering negative preview…",
                    style = OneUiTokens.BarLabelStyle,
                    color = OneUiTokens.TextSecondary
                )
            }
        }

        // Primary CTA: Open straight into Darkroom (restoring Room v3 NegativeRecipe)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(OneUiTokens.PillShape)
                .background(OneUiTokens.ChipActiveFill)
                .clickable(onClick = onEditInDarkroom),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_edit),
                    contentDescription = null,
                    tint = OneUiTokens.ChipActiveText,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Edit in Darkroom",
                    style = OneUiTokens.ReadoutStyle,
                    color = OneUiTokens.ChipActiveText
                )
            }
        }

        // Direct Gallery Save Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LightboxActionTile(
                iconRes = R.drawable.ic_agx_quick_save,
                title = "Quick Save",
                subtitle = "Hybrid · 8b P3",
                enabled = !isBusy,
                onClick = onQuickSaveHybrid,
                modifier = Modifier.weight(1f)
            )
            LightboxActionTile(
                iconRes = R.drawable.ic_agx_develop_mc,
                title = "Full Physics",
                subtitle = "Monte Carlo · 8b P3",
                accent = OneUiTokens.SamsungBlue,
                enabled = !isBusy,
                onClick = onDevelopMonteCarlo,
                modifier = Modifier.weight(1f)
            )
        }

        // Secondary Actions Row: Share sRGB JPEG, Pin/Protect, Delete
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OneUiPill(
                label = "Share JPEG",
                selected = false,
                onClick = onShareJpeg,
                iconRes = R.drawable.ic_agx_share,
                enabled = !isBusy,
                height = 40.dp,
                modifier = Modifier.weight(1f)
            )
            OneUiPill(
                label = if (entity.isPinned) "Pinned" else "Pin",
                selected = entity.isPinned,
                onClick = onTogglePin,
                iconRes = R.drawable.ic_agx_pin,
                useBlueAccent = true,
                height = 40.dp
            )
            OneUiPill(
                label = "Delete",
                selected = false,
                onClick = onRequestDelete,
                iconRes = R.drawable.ic_agx_delete,
                height = 40.dp
            )
        }
    }
}

@Composable
private fun LightboxActionTile(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = OneUiTokens.TextPrimary,
    enabled: Boolean = true
) {
    Row(
        modifier = modifier
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.ChipInactive)
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = title,
            tint = if (enabled) accent else OneUiTokens.TickMuted,
            modifier = Modifier.size(20.dp)
        )
        Column {
            Text(
                text = title,
                style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                color = if (enabled) OneUiTokens.TextPrimary else OneUiTokens.TickMuted,
                maxLines = 1
            )
            Text(
                text = subtitle,
                style = OneUiTokens.BarLabelStyle.copy(fontSize = 10.sp),
                color = OneUiTokens.TextSecondary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun FilmRollPurgeDialog(
    initial: PurgePolicySettings,
    onDismiss: () -> Unit,
    onSave: (PurgePolicySettings) -> Unit,
    onRunNow: (PurgePolicySettings) -> Unit
) {
    var days by remember { mutableStateOf(initial.autoPurgeDays) }
    var capMb by remember { mutableStateOf(initial.maxStorageCapMb) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OneUiTokens.TraySurface,
        shape = OneUiTokens.TrayShape,
        title = {
            Text(
                "Film Roll Auto-Purge",
                style = OneUiTokens.TitleStyle,
                color = OneUiTokens.TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Purges old unpinned private DNG negatives while preserving pinned rolls and all Gallery exports.",
                    style = OneUiTokens.BarLabelStyle.copy(fontSize = 12.sp),
                    color = OneUiTokens.TextSecondary
                )
                Text("Retention Age", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "Off", 7 to "7d", 14 to "14d", 30 to "30d").forEach { (d, label) ->
                        OneUiPill(
                            label = label,
                            selected = days == d,
                            onClick = { days = d },
                            useBlueAccent = true,
                            height = 32.dp,
                            horizontalPadding = 10.dp
                        )
                    }
                }
                Text("Private Storage Cap", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1024 to "1 GB", 2048 to "2 GB", 4096 to "4 GB", 0 to "None").forEach { (mb, label) ->
                        OneUiPill(
                            label = label,
                            selected = capMb == mb,
                            onClick = { capMb = mb },
                            useBlueAccent = true,
                            height = 32.dp,
                            horizontalPadding = 10.dp
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { onRunNow(PurgePolicySettings(days, capMb)) }) {
                    Text("Purge Now", color = OneUiTokens.TextSecondary)
                }
                TextButton(onClick = { onSave(PurgePolicySettings(days, capMb)) }) {
                    Text("Save", color = OneUiTokens.SamsungBlue, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = OneUiTokens.TextSecondary)
            }
        }
    )
}
