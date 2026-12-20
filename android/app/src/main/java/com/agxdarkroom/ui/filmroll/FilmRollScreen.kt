package com.agxdarkroom.ui.filmroll

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.AboutAgxSheet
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

/**
 * Bounded 16 MB in-memory LRU cache for Film Roll thumbnails keyed on versioned file paths.
 */
private object FilmRollThumbCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun getOrDecode(path: String, maxEdgePx: Int): Bitmap? {
        val key = "$path@$maxEdgePx"
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        val file = File(path)
        if (!file.exists()) return null
        val decoded = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxDim / sample > maxEdgePx * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull() ?: return null
        cache.put(key, decoded)
        return decoded
    }
}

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

    var lightboxModeName by rememberSaveable { mutableStateOf(LightboxViewMode.NEGATIVE.name) }
    val lightboxMode = LightboxViewMode.entries.firstOrNull { it.name == lightboxModeName } ?: LightboxViewMode.NEGATIVE

    var selectedEntityId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingDeleteEntity by remember { mutableStateOf<NegativeEntity?>(null) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showPurgeDialog by remember { mutableStateOf(false) }
    var showAboutSheet by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var exportProgress by remember { mutableStateOf(RollExportProgress()) }

    val selectedEntity = remember(negatives, selectedEntityId) {
        selectedEntityId?.let { id -> negatives.firstOrNull { it.id == id } }
    }

    // Cancel any in-flight native MC export cleanly when navigating away from Film Roll!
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
                        iconRes = R.drawable.ic_agx_manual_controls,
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
                            text = { Text("About AgX Darkroom", style = OneUiTokens.PillStyle, color = OneUiTokens.TextSecondary) },
                            onClick = {
                                showOverflowMenu = false
                                showAboutSheet = true
                            }
                        )
                    }
                }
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
                            onClick = { cancelAndReturn() },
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
            // Clean 3-Column Samsung Gallery-Style Lightbox Grid (zero card clutter!)
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(negatives, key = { it.id }) { neg ->
                    GalleryNegativeTile(
                        entity = neg,
                        lightboxMode = lightboxMode,
                        onTap = { selectedEntityId = neg.id }
                    )
                }
            }
        }
    }

    // Detail Lightbox Modal Sheet on Tap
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
                    lightboxModeName = if (lightboxMode == LightboxViewMode.NEGATIVE) {
                        LightboxViewMode.POSITIVE.name
                    } else {
                        LightboxViewMode.NEGATIVE.name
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
                            stageLabel = "Initializing full-res 3-stratum bath..."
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

@Composable
private fun rememberCachedThumb(
    entity: NegativeEntity,
    mode: LightboxViewMode,
    maxEdgePx: Int
): Bitmap? {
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
            !primaryPath.isNullOrBlank() && File(primaryPath).exists() -> primaryPath
            !fallbackPath.isNullOrBlank() && File(fallbackPath).exists() -> fallbackPath
            else -> null
        }
    }
    val bmp by produceState<Bitmap?>(initialValue = null, resolvedPath, maxEdgePx) {
        value = withContext(Dispatchers.IO) {
            resolvedPath?.let { FilmRollThumbCache.getOrDecode(it, maxEdgePx) }
        }
    }
    return bmp
}

/**
 * Clean Samsung Gallery-style square thumbnail tile (zero card text clutter).
 */
@Composable
private fun GalleryNegativeTile(
    entity: NegativeEntity,
    lightboxMode: LightboxViewMode,
    onTap: () -> Unit
) {
    val stock = FilmStock.fromId(entity.stockId)
    val thumbBmp = rememberCachedThumb(entity, lightboxMode, maxEdgePx = 360)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(OneUiTokens.TraySurface)
            .clickable(onClick = onTap),
        contentAlignment = Alignment.Center
    ) {
        Crossfade(
            targetState = thumbBmp,
            animationSpec = tween(durationMillis = 220),
            label = "galleryTileCrossfade"
        ) { bmp ->
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stock.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(OneUiTokens.TraySurface),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stock.shortName,
                        style = OneUiTokens.BarLabelStyle.copy(fontSize = 10.sp),
                        color = OneUiTokens.TickMuted
                    )
                }
            }
        }

        // Minimal corner pin & saved indicators only
        if (entity.isPinned) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(OneUiTokens.CanvasBlack.copy(alpha = 0.62f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_pin),
                    contentDescription = "Pinned",
                    tint = OneUiTokens.SamsungBlue,
                    modifier = Modifier.size(12.dp)
                )
            }
        }

        if (entity.autoDevelopStatus == NegativeEntity.STATUS_DEVELOPED) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(OneUiTokens.SamsungBlue)
            )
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
    val lens = LensProfile.fromId(entity.lensProfileId)
    val thumbBmp = rememberCachedThumb(entity, lightboxMode, maxEdgePx = 720)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = OneUiTokens.SidePadding)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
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
                val lensTag = if (lens != LensProfile.NATIVE_OFF) " · ${lens.shortName}" else ""
                val evTag = if (kotlin.math.abs(entity.exposureEv) > 0.04f) {
                    " · %+.1f EV".format(entity.exposureEv)
                } else {
                    ""
                }
                Text(
                    text = "${entity.width}×${entity.height} · $focalTag$lensTag$evTag",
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

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(OneUiTokens.CardShape)
                .background(OneUiTokens.CanvasBlack),
            contentAlignment = Alignment.Center
        ) {
            Crossfade(
                targetState = thumbBmp,
                animationSpec = tween(220),
                label = "sheetPreviewCrossfade"
            ) { bmp ->
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stock.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "Developing negative preview…",
                            style = OneUiTokens.BarLabelStyle,
                            color = OneUiTokens.TextSecondary
                        )
                    }
                }
            }
        }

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
            Text("Film Roll Auto-Purge", style = OneUiTokens.TitleStyle, color = OneUiTokens.TextPrimary)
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
