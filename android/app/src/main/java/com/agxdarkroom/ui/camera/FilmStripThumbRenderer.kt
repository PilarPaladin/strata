package com.agxdarkroom.ui.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import com.agxdarkroom.nativebridge.NativeLut3D
import kotlin.math.floor

/**
 * Renders lightweight 96x96 LUT-graded Film Strip thumbnails from either a live neutral
 * viewfinder snapshot or a clean architectural fallback scene, using each film stock's
 * real Vulkan-baked 33x33x33 3D LUT.
 */
object FilmStripThumbRenderer {
    private const val THUMB_SIZE = 96

    /**
     * Generates a clean, balanced miniature reference scene bitmap (warm sunlit wall,
     * cool dark slate accent, green foliage, warm timber floor, soft practical glow)
     * used before the first live camera frame arrives or when camera permission is denied.
     */
    fun createFallbackReferenceBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(THUMB_SIZE, THUMB_SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val s = THUMB_SIZE.toFloat()

        // Warm neutral sunlit wall (left 65%)
        p.shader = LinearGradient(
            0f, 0f, s * 0.65f, s * 0.68f,
            intArrayOf(
                android.graphics.Color.rgb(206, 196, 178),
                android.graphics.Color.rgb(228, 219, 200)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, s * 0.65f, s * 0.68f, p)

        // Deep slate-blue accent wall (right 35%)
        p.shader = LinearGradient(
            s * 0.65f, 0f, s, s * 0.68f,
            intArrayOf(
                android.graphics.Color.rgb(54, 78, 96),
                android.graphics.Color.rgb(18, 36, 54)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        c.drawRect(s * 0.65f, 0f, s, s * 0.68f, p)

        // Bright architectural panel
        p.shader = null
        p.color = android.graphics.Color.rgb(240, 236, 228)
        c.drawRect(s * 0.12f, s * 0.14f, s * 0.56f, s * 0.68f, p)

        // Subtle warm highlight lamp glow near upper center-right
        p.color = android.graphics.Color.argb(145, 255, 240, 195)
        c.drawCircle(s * 0.58f, s * 0.18f, s * 0.11f, p)

        // Warm timber floor
        p.shader = LinearGradient(
            0f, s * 0.68f, 0f, s,
            intArrayOf(
                android.graphics.Color.rgb(166, 90, 42),
                android.graphics.Color.rgb(96, 44, 18)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, s * 0.68f, s, s, p)

        // Rich botanical green leaf accent
        p.shader = null
        p.color = android.graphics.Color.rgb(34, 88, 44)
        c.drawOval(s * 0.06f, s * 0.48f, s * 0.28f, s * 0.78f, p)

        return bmp
    }

    /**
     * Shared center-cropped 96x96 LUT-graded Film Stock thumbnail builder used by both
     * Darkroom and FullScreenPhotoViewer (eliminates duplication & recycled-bitmap hazards — P2 #30).
     */
    fun buildLutGradedStockThumbs(
        base: Bitmap,
        luts: Map<com.agxdarkroom.nativebridge.FilmStock, NativeLut3D>
    ): Map<com.agxdarkroom.nativebridge.FilmStock, Bitmap> {
        if (base.isRecycled || base.width <= 0 || base.height <= 0) return emptyMap()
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
                if (square !== base && !square.isRecycled) square.recycle()
            }
        } else {
            square
        }
        return com.agxdarkroom.nativebridge.FilmStock.entries.associateWith { stock ->
            applyLut3D(scaled, luts[stock])
        }.also { resultMap ->
            if (scaled !== base && !scaled.isRecycled && resultMap.values.none { it === scaled }) {
                scaled.recycle()
            }
        }
    }

    /**
     * Applies a Vulkan-baked [NativeLut3D] (e.g. 33x33x33 RGBA8) to [source] via trilinear
     * interpolation, matching ViewfinderGlRenderer's 3D texture sampling.
     */
    fun applyLut3D(source: Bitmap, lut: NativeLut3D?): Bitmap {
        val bytes = lut?.rgba8 ?: return source.copy(Bitmap.Config.ARGB_8888, false)
        val n = lut.size
        if (n < 2 || bytes.size < n * n * n * 4) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val w = source.width
        val h = source.height
        val srcPixels = IntArray(w * h)
        source.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val dstPixels = IntArray(w * h)

        val scale = (n - 1).toFloat() / 255.0f
        val maxIdx = n - 1
        val planeStride = n * n

        for (i in srcPixels.indices) {
            val px = srcPixels[i]
            val rf = ((px ushr 16) and 0xFF) * scale
            val gf = ((px ushr 8) and 0xFF) * scale
            val bf = (px and 0xFF) * scale

            val r0 = floor(rf).toInt().coerceIn(0, maxIdx)
            val g0 = floor(gf).toInt().coerceIn(0, maxIdx)
            val b0 = floor(bf).toInt().coerceIn(0, maxIdx)
            val r1 = (r0 + 1).coerceAtMost(maxIdx)
            val g1 = (g0 + 1).coerceAtMost(maxIdx)
            val b1 = (b0 + 1).coerceAtMost(maxIdx)

            val fr = rf - r0
            val fg = gf - g0
            val fb = bf - b0

            val idx000 = (b0 * planeStride + g0 * n + r0) * 4
            val idx100 = (b0 * planeStride + g0 * n + r1) * 4
            val idx010 = (b0 * planeStride + g1 * n + r0) * 4
            val idx110 = (b0 * planeStride + g1 * n + r1) * 4
            val idx001 = (b1 * planeStride + g0 * n + r0) * 4
            val idx101 = (b1 * planeStride + g0 * n + r1) * 4
            val idx011 = (b1 * planeStride + g1 * n + r0) * 4
            val idx111 = (b1 * planeStride + g1 * n + r1) * 4

            val outR = trilinearChannel(bytes, 0, idx000, idx100, idx010, idx110, idx001, idx101, idx011, idx111, fr, fg, fb)
            val outG = trilinearChannel(bytes, 1, idx000, idx100, idx010, idx110, idx001, idx101, idx011, idx111, fr, fg, fb)
            val outB = trilinearChannel(bytes, 2, idx000, idx100, idx010, idx110, idx001, idx101, idx011, idx111, fr, fg, fb)

            dstPixels[i] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
        }

        return Bitmap.createBitmap(dstPixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun trilinearChannel(
        bytes: ByteArray,
        ch: Int,
        i000: Int,
        i100: Int,
        i010: Int,
        i110: Int,
        i001: Int,
        i101: Int,
        i011: Int,
        i111: Int,
        fr: Float,
        fg: Float,
        fb: Float
    ): Int {
        val c000 = bytes[i000 + ch].toInt() and 0xFF
        val c100 = bytes[i100 + ch].toInt() and 0xFF
        val c010 = bytes[i010 + ch].toInt() and 0xFF
        val c110 = bytes[i110 + ch].toInt() and 0xFF
        val c001 = bytes[i001 + ch].toInt() and 0xFF
        val c101 = bytes[i101 + ch].toInt() and 0xFF
        val c011 = bytes[i011 + ch].toInt() and 0xFF
        val c111 = bytes[i111 + ch].toInt() and 0xFF

        val c00 = c000 + (c100 - c000) * fr
        val c10 = c010 + (c110 - c010) * fr
        val c01 = c001 + (c101 - c001) * fr
        val c11 = c011 + (c111 - c011) * fr

        val c0 = c00 + (c10 - c00) * fg
        val c1 = c01 + (c11 - c01) * fg

        return (c0 + (c1 - c0) * fb + 0.5f).toInt().coerceIn(0, 255)
    }
}
