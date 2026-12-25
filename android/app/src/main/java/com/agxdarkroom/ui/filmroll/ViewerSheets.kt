package com.agxdarkroom.ui.filmroll

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agxdarkroom.R
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.QuartzDateStampUi
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.strataSafeBottomInsetDp
import com.agxdarkroom.ui.darkroom.DarkroomMath
import com.agxdarkroom.ui.theme.StrataTheme
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val FULL_GALLERY_DATE_FMT = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy · HH:mm", Locale.getDefault())

/**
 * Samsung One UI 9 bottom-anchored rounded popup dialog (matching One UI Gallery's
 * native confirmation & action dialogs — NOT a tall slide-up ModalBottomSheet).
 * Captures the host window's safe navigation/gesture bar inset BEFORE entering [Dialog]
 * so the rounded popup always floats cleanly above Samsung's bottom gesture pill with
 * generous visual breathing room.
 */
@Composable
fun OneUiBottomPopupDialog(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    val colors = StrataTheme.colors
    val spacing = StrataTheme.spacing
    val hostSafeBottom = strataSafeBottomInsetDp()
    val cardShape = RoundedCornerShape(28.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val dialogSafeBottom = maxOf(strataSafeBottomInsetDp(), hostSafeBottom)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.canvas.copy(alpha = 0.56f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .padding(
                    start = 14.dp,
                    end = 14.dp,
                    top = 12.dp,
                    bottom = dialogSafeBottom + spacing.popupBottomBuffer
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, cardShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                content()
            }
        }
    }
}

/**
 * Native One UI 9 bottom-anchored confirmation popup (matching Samsung Gallery's
 * "Move this item to Recycle bin?" dialog with `Cancel | Action` bottom row).
 */
@Composable
fun OneUiConfirmPopupDialog(
    message: String,
    supportingText: String? = null,
    confirmLabel: String,
    cancelLabel: String = "Cancel",
    isDestructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography

    OneUiBottomPopupDialog(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 24.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = message,
                    style = typography.sheetTitle.copy(fontSize = 18.sp, fontWeight = FontWeight.Medium),
                    color = colors.textPrimary
                )
                if (!supportingText.isNullOrBlank()) {
                    Text(
                        text = supportingText,
                        style = typography.listKey.copy(fontSize = 13.5.sp),
                        color = colors.textSecondary
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .strataPressable(pressedScale = 0.95f, onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = cancelLabel,
                        style = typography.listValue.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }

                Box(
                    modifier = Modifier
                        .size(width = 1.dp, height = 22.dp)
                        .background(colors.sheetDivider)
                )

                Box(
                    modifier = Modifier
                        .weight(1.25f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .strataPressable(pressedScale = 0.95f, onClick = onConfirm),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = confirmLabel,
                        style = typography.listValue.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                        color = if (isDestructive) colors.danger else colors.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Clean One UI 9 Save Popup Dialog (no slide-up bottom sheet!) with 3 clearly named export options:
 * 1. Quick Develop — Fast hybrid grain · Display P3 JPEG
 * 2. Studio Develop — Full-resolution Monte Carlo physics · Display P3 JPEG
 * 3. Original DNG — Unprocessed 16-bit RAW negative copy to Gallery/Downloads
 */
@Composable
fun OneUiSavePopupDialog(
    stockName: String,
    isBusy: Boolean,
    onQuickDevelop: () -> Unit,
    onStudioDevelop: () -> Unit,
    onOriginalDng: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography

    OneUiBottomPopupDialog(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 22.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Save",
                    style = typography.sheetTitle.copy(fontSize = 19.sp),
                    color = colors.textPrimary
                )
                Text(
                    text = stockName,
                    style = typography.caption,
                    color = colors.textSecondary
                )
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                SavePopupOptionRow(
                    iconRes = R.drawable.ic_agx_quick_save,
                    title = "Quick Develop",
                    subtitle = "Fast hybrid grain · Display P3 JPEG",
                    iconTint = colors.textPrimary,
                    enabled = !isBusy,
                    onClick = onQuickDevelop
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    thickness = 0.75.dp,
                    color = colors.sheetDivider
                )
                SavePopupOptionRow(
                    iconRes = R.drawable.ic_agx_develop_mc,
                    title = "Studio Develop",
                    subtitle = "Full-resolution Monte Carlo physics · Display P3 JPEG",
                    iconTint = colors.accentPrimary,
                    enabled = !isBusy,
                    onClick = onStudioDevelop
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    thickness = 0.75.dp,
                    color = colors.sheetDivider
                )
                SavePopupOptionRow(
                    iconRes = R.drawable.ic_strata_download,
                    title = "Original DNG",
                    subtitle = "Unprocessed 16-bit RAW negative copy to Gallery/Downloads",
                    iconTint = colors.textPrimary,
                    enabled = !isBusy,
                    onClick = onOriginalDng
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 20.dp),
                thickness = 0.75.dp,
                color = colors.sheetDivider
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(46.dp)
                    .clip(CircleShape)
                    .strataPressable(pressedScale = 0.96f, onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Cancel",
                    style = typography.listValue.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                    color = colors.textSecondary
                )
            }
        }
    }
}

@Composable
private fun SavePopupOptionRow(
    iconRes: Int,
    title: String,
    subtitle: String,
    iconTint: Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = title,
            tint = if (enabled) iconTint else colors.textMuted,
            modifier = Modifier.size(21.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = typography.listValue.copy(fontSize = 15.5.sp),
                color = if (enabled) colors.textPrimary else colors.textMuted
            )
            Text(
                text = subtitle,
                style = typography.caption,
                color = colors.textSecondary
            )
        }
        Icon(
            painter = painterResource(R.drawable.ic_strata_chevron_right),
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(15.dp)
        )
    }
}

/**
 * Samsung One UI Gallery-style Push-Up Details & EXIF Panel:
 * - Clean top edge (no drag bar handle)
 * - Swiping down anywhere on the panel (when scrolled to top) collapses back to full-screen
 * - Swiping left or right anywhere on the panel swaps to the next / previous photo
 * - Displays Film Stock, Lens Optics, Aspect Ratio, Date, Development, Focal Length, and Exposure
 *   (no Status row) with full safe-area bottom clearance above the gesture bar.
 */
@Composable
fun PhotoDetailsPushUpPanel(
    entity: NegativeEntity,
    deviceLenses: List<VerifiedRawLens>,
    onCollapse: () -> Unit,
    onSwipeNextPhoto: () -> Unit,
    onSwipePrevPhoto: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val spacing = StrataTheme.spacing
    val safeBottom = strataSafeBottomInsetDp()
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 56.dp.toPx() }
    val scrollState = rememberScrollState()

    val stock = FilmStock.fromId(entity.stockId)
    val lens = LensProfile.fromId(entity.lensProfileId)
    val aspect = AspectRatioPreset.fromId(entity.aspectRatioMode)
    val fullDateStr = remember(entity.capturedAtMs) {
        runCatching {
            Instant.ofEpochMilli(entity.capturedAtMs)
                .atZone(ZoneId.systemDefault())
                .format(FULL_GALLERY_DATE_FMT)
        }.getOrDefault(formatDetailDateTime(entity.capturedAtMs))
    }
    val fileName = remember(entity.dngPath) { File(entity.dngPath).name }
    val focalLabel = remember(entity, deviceLenses) {
        NegativeMetadataResolver.formatEffectiveFocalLabel(entity, deviceLenses) ?: "—"
    }
    val fileSizeMb = "%.2f MB".format(entity.fileSizeBytes / (1024f * 1024f))
    val megapixels = if (entity.width > 0 && entity.height > 0) {
        val mp = (entity.width.toLong() * entity.height.toLong()) / 1_000_000.0
        "${mp.roundToInt().coerceAtLeast(1)}MP"
    } else {
        null
    }
    val dateStampValue = remember(entity.capturedAtMs, entity.dateStampMode, entity.dateStampFormat, entity.dateStampCustomYear) {
        if (entity.dateStampMode == DateStampMode.OFF.id) {
            "Off"
        } else {
            val cal = NegativeMetadataResolver.calendarDateFromEpochMillis(entity.capturedAtMs)
            val yr = if (entity.dateStampMode == DateStampMode.RETRO_CUSTOM_YEAR.id) {
                entity.dateStampCustomYear
            } else {
                cal.year
            }
            QuartzDateStampUi.formatDate(entity.dateStampFormat, yr, cal.month, cal.day)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(shapes.sheetTop)
            .background(colors.surfaceSheet)
            .border(0.75.dp, colors.hairlineBorder, shapes.sheetTop)
            .pointerInput(entity.id) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    val startedAtTop = scrollState.value == 0
                    var totalDx = 0f
                    var totalDy = 0f
                    var handled = false

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) {
                            if (!handled) {
                                val absX = abs(totalDx)
                                val absY = abs(totalDy)
                                when {
                                    absX > swipeThresholdPx && absX > absY * 1.25f -> {
                                        if (totalDx < 0f) onSwipeNextPhoto() else onSwipePrevPhoto()
                                    }
                                    startedAtTop && totalDy > swipeThresholdPx && absY > absX * 1.2f -> {
                                        onCollapse()
                                    }
                                }
                            }
                            break
                        }
                        val delta = change.positionChange()
                        totalDx += delta.x
                        totalDy += delta.y

                        // Consume clean horizontal photo-swap or downward collapse from top so scroll stays crisp
                        if (abs(totalDx) > 28f && abs(totalDx) > abs(totalDy) * 1.35f) {
                            change.consume()
                        } else if (startedAtTop && totalDy > 24f && abs(totalDy) > abs(totalDx) * 1.3f) {
                            change.consume()
                            if (totalDy > swipeThresholdPx * 1.25f && !handled) {
                                handled = true
                                onCollapse()
                            }
                        }
                    }
                }
            }
    ) {
        // Gallery-style Date/File summary header (no drag bar handle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 18.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = fullDateStr.ifBlank { "Details & EXIF" },
                    style = typography.sheetTitle.copy(fontSize = 16.5.sp),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = fileName,
                    style = typography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val summaryParts = buildList {
                    add(fileSizeMb)
                    if (entity.width > 0 && entity.height > 0) add("${entity.width}×${entity.height}")
                    megapixels?.let(::add)
                    add("16-bit DNG")
                }.joinToString("  |  ")
                Text(
                    text = summaryParts,
                    style = typography.captionTabular.copy(fontWeight = FontWeight.Normal),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Text(
                text = "Done",
                style = typography.chipLabelActive,
                color = colors.accentPrimary,
                modifier = Modifier
                    .clip(CircleShape)
                    .strataPressable(pressedScale = 0.92f, onClick = onCollapse)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 20.dp),
            thickness = 0.75.dp,
            color = colors.sheetDivider
        )

        // Scrollable Film Recipe + Hardware EXIF groups (no Status row, safe bottom clearance)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp)
                .padding(top = 14.dp, bottom = safeBottom + spacing.viewerBottomBuffer),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                DetailRow("Film Stock", stock.displayName)
                DetailDivider()
                val lensVal = when {
                    lens == LensProfile.NATIVE_OFF -> "Native Off"
                    lens.isFixedAperture -> "${lens.shortName} · f/${lens.minFNumber.roundToInt()}"
                    else -> "${lens.shortName} · f/${"%.1f".format(entity.opticalStopF)}"
                }
                DetailRow("Lens Optics", lensVal)
                DetailDivider()
                DetailRow("Aspect Ratio", aspect.portraitLabel)
                DetailDivider()
                DetailRow("Date", dateStampValue)
                if (abs(entity.exposureEv) > 0.04f || abs(entity.pushPullStops) > 0.04f) {
                    DetailDivider()
                    val expSummary = buildList {
                        if (abs(entity.exposureEv) > 0.04f) add("%+.1f EV".format(entity.exposureEv))
                        if (abs(entity.pushPullStops) > 0.04f) add("Push/Pull %+.1f".format(entity.pushPullStops))
                    }.joinToString(" · ")
                    DetailRow("Development", expSummary)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                DetailRow("Focal Length", focalLabel)
                if (entity.fNumber > 0f || entity.exposureTimeSec > 0f || entity.iso > 0) {
                    DetailDivider()
                    val expParts = buildList {
                        if (entity.fNumber > 0f) add("f/%.1f".format(entity.fNumber))
                        if (entity.exposureTimeSec > 0f) {
                            DarkroomMath.formatExposureTime(entity.exposureTimeSec).takeIf { it.isNotBlank() }?.let(::add)
                        }
                        if (entity.iso > 0) add("ISO ${entity.iso}")
                    }.joinToString(" · ")
                    DetailRow("Exposure", expParts)
                }
            }
        }
    }
}

@Composable
private fun DetailDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.75.dp,
        color = StrataTheme.colors.sheetDivider
    )
}

@Composable
private fun DetailRow(key: String, value: String) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = key, style = typography.listKey, color = colors.textSecondary)
        Text(
            text = value,
            style = typography.listValue,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp)
        )
    }
}
