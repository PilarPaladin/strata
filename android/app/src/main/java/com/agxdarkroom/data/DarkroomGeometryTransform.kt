package com.agxdarkroom.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.exifinterface.media.ExifInterface
import com.agxdarkroom.nativebridge.AgxPipelineManager
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Post-render Darkroom geometry & artistic vignette transform helper (P1 #14).
 *
 * No Double-Transform Contract:
 * - Vulkan applies `cropFactor`, `aspectRatioMode`, and optical lens vignetting (`lensProfileId`).
 * - This helper applies ONLY the 8 Room v10 post-render transforms (`rotateQuarterTurns`,
 *   `flipHorizontal`, `straightenDegrees`, `cropLeft/Top/Right/Bottom`, `vignetteStrength`),
 *   matching `DarkroomCanvas.kt` identically for Gallery exports, `FullResMcCache`, Viewer
 *   previews, and thumbnails.
 */
data class DarkroomGeometryEdit(
    val rotateQuarterTurns: Int = 0,
    val flipHorizontal: Boolean = false,
    val straightenDegrees: Float = 0.0f,
    val cropLeft: Float = 0.0f,
    val cropTop: Float = 0.0f,
    val cropRight: Float = 1.0f,
    val cropBottom: Float = 1.0f,
    val vignetteStrength: Float = 0.0f
) {
    val normTurns: Int get() = ((rotateQuarterTurns % 4) + 4) % 4
    val cleanStraighten: Float get() = if (abs(straightenDegrees) < 0.05f) 0f else straightenDegrees.coerceIn(-45f, 45f)
    val cleanVignette: Float get() = if (vignetteStrength < 0.005f) 0f else vignetteStrength.coerceIn(0f, 1f)
    val hasCustomCrop: Boolean
        get() = cropLeft > 0.002f || cropTop > 0.002f || cropRight < 0.998f || cropBottom < 0.998f

    val hasAnyTransform: Boolean
        get() = normTurns != 0 || flipHorizontal || cleanStraighten != 0f || hasCustomCrop || cleanVignette > 0f

    companion object {
        val IDENTITY = DarkroomGeometryEdit()

        fun fromRecipe(recipe: NegativeRecipe): DarkroomGeometryEdit {
            val c = recipe.clamped()
            return DarkroomGeometryEdit(
                rotateQuarterTurns = c.rotateQuarterTurns,
                flipHorizontal = c.flipHorizontal,
                straightenDegrees = c.straightenDegrees,
                cropLeft = c.cropLeft,
                cropTop = c.cropTop,
                cropRight = c.cropRight,
                cropBottom = c.cropBottom,
                vignetteStrength = c.vignetteStrength
            )
        }

        fun fromEntity(entity: NegativeEntity): DarkroomGeometryEdit = fromRecipe(entity.toRecipe())
    }
}

object DarkroomGeometryTransform {

    /**
     * Converts raw Vulkan RGBA8 into a Display P3 bitmap + target EXIF orientation:
     * - When [geom.hasAnyTransform] is `false`, returns the unrotated Display P3 bitmap +
     *   [exifOrientation] (preserving P0 #13 zero-duplicate-rotation heap savings on 50 MP shots).
     * - When [geom.hasAnyTransform] is `true`, applies EXIF orientation + [geom] once and returns
     *   the final upright Display P3 bitmap + `ORIENTATION_NORMAL`.
     */
    fun rgba8ToExportDisplayP3Bitmap(
        rgba8: ByteArray,
        width: Int,
        height: Int,
        exifOrientation: Int,
        geom: DarkroomGeometryEdit
    ): Pair<Bitmap, Int> {
        val expectedBytes = width.toLong() * height.toLong() * 4L
        require(width > 0 && height > 0 && rgba8.size.toLong() >= expectedBytes) {
            "Invalid RGBA8 buffer: ${rgba8.size} bytes for ${width}x${height}"
        }
        val displayP3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val rawBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, displayP3)
        rawBmp.copyPixelsFromBuffer(ByteBuffer.wrap(rgba8, 0, expectedBytes.toInt()))
        if (!geom.hasAnyTransform) {
            val safeOrient = if (exifOrientation in 1..8) exifOrientation else ExifInterface.ORIENTATION_NORMAL
            return rawBmp to safeOrient
        }
        val upright = AgxPipelineManager.applyExifOrientation(rawBmp, exifOrientation)
        val transformed = applyToUprightBitmap(upright, geom)
        return transformed to ExifInterface.ORIENTATION_NORMAL
    }

    /**
     * Applies [geom] (rotate 90° turns, straighten + inscribed auto-scale, horizontal flip,
     * normalized crop rect, and exact `DarkroomCanvas` radial vignette) to an already-upright
     * Display P3 / sRGB [Bitmap], recycling intermediate bitmaps cleanly.
     */
    fun applyToUprightBitmap(source: Bitmap, geom: DarkroomGeometryEdit): Bitmap {
        if (!geom.hasAnyTransform) return source

        val srcW = source.width
        val srcH = source.height
        val quarterRotated = (geom.normTurns % 2) == 1
        val frameW = if (quarterRotated) srcH else srcW
        val frameH = if (quarterRotated) srcW else srcH

        val rad = Math.toRadians(abs(geom.cleanStraighten).toDouble())
        val autoScale = if (geom.cleanStraighten != 0f) {
            (cos(rad) + sin(rad)).toFloat().coerceIn(1f, 1.5f)
        } else {
            1f
        }
        val totalDeg = geom.normTurns * 90f + geom.cleanStraighten
        val flipSignX = if (geom.flipHorizontal) -1f else 1f

        val cropL = (geom.cropLeft.coerceIn(0f, 0.85f) * frameW).roundToInt().coerceIn(0, (frameW - 1).coerceAtLeast(0))
        val cropT = (geom.cropTop.coerceIn(0f, 0.85f) * frameH).roundToInt().coerceIn(0, (frameH - 1).coerceAtLeast(0))
        val cropR = (geom.cropRight.coerceIn(0.15f, 1f) * frameW).roundToInt().coerceIn(cropL + 1, frameW)
        val cropB = (geom.cropBottom.coerceIn(0.15f, 1f) * frameH).roundToInt().coerceIn(cropT + 1, frameH)
        val outW = (cropR - cropL).coerceAtLeast(1)
        val outH = (cropB - cropT).coerceAtLeast(1)

        val cs = source.colorSpace ?: ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888, true, cs)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Match DarkroomCanvas Level 3 + Level 2 order:
        // 1. Center source at origin
        // 2. Scale by (autoScale * flipSignX, autoScale), then rotate by totalDeg
        // 3. Translate to center of oriented frame (frameW/2, frameH/2)
        // 4. Offset by (-cropL, -cropT) into final cropped output canvas
        val m = Matrix().apply {
            postTranslate(-srcW * 0.5f, -srcH * 0.5f)
            postScale(autoScale * flipSignX, autoScale)
            if (totalDeg != 0f) postRotate(totalDeg)
            postTranslate(frameW * 0.5f - cropL, frameH * 0.5f - cropT)
        }
        canvas.drawBitmap(source, m, paint)

        if (geom.cleanVignette > 0f) {
            val boosted = (geom.cleanVignette * 1.5f).coerceIn(0f, 1.5f)
            val outerAlpha = (0.94f * (boosted / 1.5f).pow(0.75f)).coerceIn(0f, 0.94f)
            val midAlpha = (0.42f * (boosted / 1.5f).pow(0.85f)).coerceIn(0f, 0.48f)
            val radius = (maxOf(outW, outH) * 0.65f).coerceAtLeast(1f)
            val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    outW * 0.5f,
                    outH * 0.5f,
                    radius,
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                        Color.argb((midAlpha * 255f).roundToInt().coerceIn(0, 255), 0, 0, 0),
                        Color.argb((outerAlpha * 255f).roundToInt().coerceIn(0, 255), 0, 0, 0)
                    ),
                    floatArrayOf(0.0f, 0.34f, 0.72f, 1.0f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), vigPaint)
        }

        if (out !== source && !source.isRecycled) {
            source.recycle()
        }
        return out
    }
}
