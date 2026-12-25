package com.agxdarkroom.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object QuartzDateStampUi {
    const val MODE_OFF = 0
    const val MODE_CAPTURE_DATE = 1
    const val MODE_RETRO_YEAR = 2

    const val FORMAT_YY_MM_DD = 0
    const val FORMAT_MM_DD_YY = 1
    const val FORMAT_DD_MM_YY = 2

    const val MIN_YEAR = 1970
    const val MAX_YEAR = 2099
    const val DEFAULT_CUSTOM_YEAR = 1998

    val RETRO_YEAR_PRESETS = listOf(1994, 1998, 2001, 2004, 2008)

    fun formatPreview(
        mode: Int,
        format: Int,
        year: Int,
        month: Int,
        day: Int
    ): String {
        if (mode == MODE_OFF) return "OFF"
        val yy = ((year % 100) + 100) % 100
        val mm = month.coerceIn(1, 12)
        val dd = day.coerceIn(1, 31)
        val yyStr = "'%02d".format(yy)
        val mmStr = "%02d".format(mm)
        val ddStr = "%02d".format(dd)
        return when (format) {
            FORMAT_MM_DD_YY -> "$mmStr $ddStr $yyStr"
            FORMAT_DD_MM_YY -> "$ddStr $mmStr $yyStr"
            else -> "$yyStr $mmStr $ddStr"
        }
    }

    fun formatCompactBadge(mode: Int, customYear: Int): String = when (mode) {
        MODE_CAPTURE_DATE -> "DATE"
        MODE_RETRO_YEAR -> "'%02d".format(((customYear % 100) + 100) % 100)
        else -> "DATE"
    }
}

/**
 * Crisp camera data-back 7-segment style DATE badge for the Camera top bar.
 * Lights up in amber-red LED glow when Quartz Date Stamp is active on any film stock.
 */
@Composable
fun QuartzDateBadge(
    active: Boolean,
    label: String = "DATE",
    rotationDegrees: Float = 0f,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ledColor = OneUiTokens.DateStampAmberRed
    val bg by animateColorAsState(
        targetValue = if (active) ledColor.copy(alpha = 0.16f) else OneUiTokens.ChipInactive,
        animationSpec = tween(160),
        label = "quartzBadgeBg"
    )
    val border by animateColorAsState(
        targetValue = if (active) ledColor.copy(alpha = 0.78f) else OneUiTokens.Hairline,
        animationSpec = tween(160),
        label = "quartzBadgeBorder"
    )
    val fg by animateColorAsState(
        targetValue = if (active) ledColor else OneUiTokens.TextSecondary,
        animationSpec = tween(160),
        label = "quartzBadgeFg"
    )

    Row(
        modifier = modifier
            .height(34.dp)
            .clip(OneUiTokens.PillShape)
            .background(bg)
            .border(1.dp, border, OneUiTokens.PillShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(if (active) ledColor else OneUiTokens.TickMuted)
        )
        Text(
            text = label,
            style = OneUiTokens.TabularCaptionStyle.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            ),
            color = fg,
            maxLines = 1,
            modifier = Modifier.rotate(rotationDegrees)
        )
    }
}

/**
 * Shared One UI Quartz Date Stamp data-back control panel used in both Camera and Darkroom.
 * Works across ALL film stocks (body-level optical LED imprint before Pass 2 halation & Pass 3 grain).
 */
@Composable
fun QuartzDateStampControls(
    mode: Int,
    format: Int,
    customYear: Int,
    resolvedYear: Int,
    resolvedMonth: Int,
    resolvedDay: Int,
    onModeChange: (Int) -> Unit,
    onFormatChange: (Int) -> Unit,
    onCustomYearChange: (Int) -> Unit,
    helperNote: String? = null,
    modifier: Modifier = Modifier
) {
    val active = mode != QuartzDateStampUi.MODE_OFF
    val ledColor = OneUiTokens.DateStampAmberRed
    val effectiveYear = if (mode == QuartzDateStampUi.MODE_RETRO_YEAR) customYear else resolvedYear
    val previewText = QuartzDateStampUi.formatPreview(
        mode = mode,
        format = format,
        year = effectiveYear,
        month = resolvedMonth,
        day = resolvedDay
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Row 1: Mode Segmented Toggle (Off / Capture / Retro) + 7-segment LED live readout
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OneUiSegmentedPill(
                options = listOf(
                    QuartzDateStampUi.MODE_OFF to "Off",
                    QuartzDateStampUi.MODE_CAPTURE_DATE to "Capture",
                    QuartzDateStampUi.MODE_RETRO_YEAR to "Retro"
                ),
                selected = mode.coerceIn(0, 2),
                onSelect = onModeChange,
                useBlueAccent = false,
                height = 32.dp
            )

            Row(
                modifier = Modifier
                    .clip(OneUiTokens.PillShape)
                    .background(if (active) ledColor.copy(alpha = 0.14f) else OneUiTokens.CanvasBlack)
                    .border(
                        width = 1.dp,
                        color = if (active) ledColor.copy(alpha = 0.65f) else OneUiTokens.Hairline,
                        shape = OneUiTokens.PillShape
                    )
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(if (active) ledColor else OneUiTokens.TickMuted)
                )
                Text(
                    text = previewText,
                    style = OneUiTokens.TabularCaptionStyle.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp
                    ),
                    color = if (active) ledColor else OneUiTokens.TickMuted,
                    maxLines = 1
                )
            }
        }

        // Row 2: Format selector ('YY MM DD | MM DD 'YY | DD MM 'YY) when active
        AnimatedVisibility(
            visible = active,
            enter = fadeIn(tween(140)) + expandVertically(tween(160)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Format",
                    style = OneUiTokens.BarLabelStyle,
                    color = OneUiTokens.TextSecondary
                )
                listOf(
                    QuartzDateStampUi.FORMAT_YY_MM_DD to "'YY MM DD",
                    QuartzDateStampUi.FORMAT_MM_DD_YY to "MM DD 'YY",
                    QuartzDateStampUi.FORMAT_DD_MM_YY to "DD MM 'YY"
                ).forEach { (fmtId, fmtLabel) ->
                    val isSelected = format == fmtId
                    QuartzAccentChip(
                        label = fmtLabel,
                        selected = isSelected,
                        accentColor = ledColor,
                        onClick = { onFormatChange(fmtId) }
                    )
                }
            }
        }

        // Row 3: Retro Year quick chips ('94, '98, '01, '04, '08) + - / YYYY / + stepper (1970..2099)
        AnimatedVisibility(
            visible = mode == QuartzDateStampUi.MODE_RETRO_YEAR,
            enter = fadeIn(tween(140)) + expandVertically(tween(160)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val clampedYear = customYear.coerceIn(QuartzDateStampUi.MIN_YEAR, QuartzDateStampUi.MAX_YEAR)
                // Compact - / YYYY / + stepper
                Row(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(OneUiTokens.PillShape)
                        .background(OneUiTokens.ChipInactive)
                        .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .height(30.dp)
                            .widthIn(min = 28.dp)
                            .clickable(enabled = clampedYear > QuartzDateStampUi.MIN_YEAR) {
                                onCustomYearChange((clampedYear - 1).coerceIn(QuartzDateStampUi.MIN_YEAR, QuartzDateStampUi.MAX_YEAR))
                            }
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "−",
                            style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.Bold),
                            color = if (clampedYear > QuartzDateStampUi.MIN_YEAR) OneUiTokens.TextPrimary else OneUiTokens.TickMuted
                        )
                    }
                    Text(
                        text = clampedYear.toString(),
                        style = OneUiTokens.TabularCaptionStyle.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = ledColor,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Box(
                        modifier = Modifier
                            .height(30.dp)
                            .widthIn(min = 28.dp)
                            .clickable(enabled = clampedYear < QuartzDateStampUi.MAX_YEAR) {
                                onCustomYearChange((clampedYear + 1).coerceIn(QuartzDateStampUi.MIN_YEAR, QuartzDateStampUi.MAX_YEAR))
                            }
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "+",
                            style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.Bold),
                            color = if (clampedYear < QuartzDateStampUi.MAX_YEAR) OneUiTokens.TextPrimary else OneUiTokens.TickMuted
                        )
                    }
                }

                QuartzDateStampUi.RETRO_YEAR_PRESETS.forEach { presetYear ->
                    val shortTag = "'%02d".format(presetYear % 100)
                    QuartzAccentChip(
                        label = shortTag,
                        selected = clampedYear == presetYear,
                        accentColor = ledColor,
                        onClick = { onCustomYearChange(presetYear) }
                    )
                }
            }
        }

        if (!helperNote.isNullOrBlank()) {
            Text(
                text = helperNote,
                style = OneUiTokens.BarLabelStyle,
                color = OneUiTokens.TextSecondary
            )
        }
    }
}

@Composable
private fun QuartzAccentChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = 0.2f) else OneUiTokens.ChipInactive,
        animationSpec = tween(140),
        label = "quartzChipBg"
    )
    val border by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = 0.85f) else OneUiTokens.Hairline,
        animationSpec = tween(140),
        label = "quartzChipBorder"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) accentColor else OneUiTokens.TextPrimary,
        animationSpec = tween(140),
        label = "quartzChipFg"
    )
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(OneUiTokens.PillShape)
            .background(bg)
            .border(1.dp, border, OneUiTokens.PillShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = OneUiTokens.TabularCaptionStyle.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            ),
            color = fg,
            maxLines = 1
        )
    }
}
