package com.agxdarkroom.ui.components

import java.util.Locale

/**
 * Shared Quartz Date Stamp formatting helpers (`date_stamp.comp` 7-segment ASCII format).
 * Always uses `Locale.US` so Arabic/Indic locales emit ASCII digits matching the 7-segment LED font.
 */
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
        val yyStr = String.format(Locale.US, "'%02d", yy)
        val mmStr = String.format(Locale.US, "%02d", mm)
        val ddStr = String.format(Locale.US, "%02d", dd)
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
