package com.agxdarkroom.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agxdarkroom.ui.theme.StrataTheme

object QuartzDateStampUi {
    const val MODE_OFF = 0
    const val MODE_CAPTURE_DATE = 1

    const val FORMAT_YY_MM_DD = 0
    const val FORMAT_MM_DD_YY = 1
    const val FORMAT_DD_MM_YY = 2

    val FORMAT_OPTIONS: List<Pair<Int, String>> = listOf(
        FORMAT_YY_MM_DD to "'YY MM DD",
        FORMAT_MM_DD_YY to "MM DD 'YY",
        FORMAT_DD_MM_YY to "DD MM 'YY"
    )

    fun formatDate(
        format: Int,
        year: Int,
        month: Int,
        day: Int
    ): String {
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

    fun formatPreview(
        mode: Int,
        format: Int,
        year: Int,
        month: Int,
        day: Int
    ): String {
        if (mode == MODE_OFF) return "OFF"
        return formatDate(format, year, month, day)
    }

    fun formatCompactBadge(mode: Int, @Suppress("UNUSED_PARAMETER") customYear: Int = 0): String =
        if (mode != MODE_OFF) "ON" else "OFF"
}

/**
 * Shared Quartz Date Stamp control panel (simplified to strictly On / Off + Format using real capture date).
 */
@Composable
fun QuartzDateStampControls(
    mode: Int,
    format: Int,
    @Suppress("UNUSED_PARAMETER") customYear: Int,
    resolvedYear: Int,
    resolvedMonth: Int,
    resolvedDay: Int,
    onModeChange: (Int) -> Unit,
    onFormatChange: (Int) -> Unit,
    @Suppress("UNUSED_PARAMETER") onCustomYearChange: (Int) -> Unit = {},
    helperNote: String? = null,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val active = mode != QuartzDateStampUi.MODE_OFF
    val previewText = QuartzDateStampUi.formatPreview(
        mode = if (active) QuartzDateStampUi.MODE_CAPTURE_DATE else QuartzDateStampUi.MODE_OFF,
        format = format,
        year = resolvedYear,
        month = resolvedMonth,
        day = resolvedDay
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val toggleBg by animateColorAsState(
                targetValue = if (active) colors.accentDate else colors.surfaceCapsule,
                animationSpec = motion.fastTween(),
                label = "sharedDateToggleBg"
            )
            val toggleFg by animateColorAsState(
                targetValue = if (active) colors.onSurfaceChipFilled else colors.textPrimary,
                animationSpec = motion.fastTween(),
                label = "sharedDateToggleFg"
            )
            Box(
                modifier = Modifier
                    .height(32.dp)
                    .clip(shapes.capsule)
                    .background(toggleBg)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                    .clickable {
                        onModeChange(
                            if (active) QuartzDateStampUi.MODE_OFF else QuartzDateStampUi.MODE_CAPTURE_DATE
                        )
                    }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (active) "Date: On" else "Date: Off",
                    style = typography.chipLabelActive,
                    color = toggleFg
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(if (active) colors.accentDate else colors.textMuted)
                )
                Text(
                    text = previewText,
                    style = typography.topBarDate,
                    color = if (active) colors.accentDate else colors.textMuted,
                    maxLines = 1
                )
            }
        }

        AnimatedVisibility(
            visible = active,
            enter = fadeIn(motion.fadeTween()) + expandVertically(motion.fastTween()),
            exit = fadeOut(motion.fadeTween()) + shrinkVertically(motion.fastTween())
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
                    style = typography.caption,
                    color = colors.textSecondary
                )
                QuartzDateStampUi.FORMAT_OPTIONS.forEach { (fmtId, fmtLabel) ->
                    val isSelected = format == fmtId
                    val bg by animateColorAsState(
                        targetValue = if (isSelected) colors.surfaceActive else colors.surfaceCapsule,
                        animationSpec = motion.fastTween(),
                        label = "sharedDateFmtBg"
                    )
                    val fg by animateColorAsState(
                        targetValue = if (isSelected) colors.textPrimary else colors.textSecondary,
                        animationSpec = motion.fastTween(),
                        label = "sharedDateFmtFg"
                    )
                    Box(
                        modifier = Modifier
                            .height(30.dp)
                            .clip(shapes.capsule)
                            .background(bg)
                            .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                            .clickable { onFormatChange(fmtId) }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = fmtLabel,
                            style = typography.captionTabular.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = fg,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (!helperNote.isNullOrBlank()) {
            Text(
                text = helperNote,
                style = typography.caption,
                color = colors.textSecondary
            )
        }
    }
}
