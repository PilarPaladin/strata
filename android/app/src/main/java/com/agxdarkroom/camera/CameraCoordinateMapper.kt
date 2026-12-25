package com.agxdarkroom.camera

import kotlin.math.abs
import kotlin.math.roundToInt

enum class FocalLengthPreset(val label: String, val equivMm: Int, val cropFactor: Float) {
    MM_23("23mm", 23, 1.0f),
    MM_28("28mm", 28, 28f / 23f),
    MM_35("35mm", 35, 35f / 23f),
    MM_50("50mm", 50, 50f / 23f);

    /**
     * Computes exact non-destructive crop factor for this target equivalent focal length
     * against any device's dynamically measured main-camera 35mm-equivalent focal length.
     */
    fun cropFactorFor(baseEquiv35mm: Float): Float =
        if (this == MM_23) 1.0f else FocalLengthMath.cropFactorForTargetMm(equivMm.toFloat(), baseEquiv35mm)

    fun labelFor(baseEquiv35mm: Float): String =
        if (this == MM_23 && baseEquiv35mm > 0f) "${baseEquiv35mm.roundToInt()}mm" else label

    companion object {
        const val BASE_MAIN_EQUIV_MM = 23f
        val DEFAULT_35MM_CROP: Float = MM_35.cropFactor

        fun formatEquivMm(cropFactor: Float, baseEquivMm: Float = BASE_MAIN_EQUIV_MM): String {
            val base = if (baseEquivMm > 0f) baseEquivMm else BASE_MAIN_EQUIV_MM
            return "${(base * cropFactor.coerceAtLeast(1.0f)).roundToInt()}mm"
        }
    }
}

/**
 * Pure Kotlin geometry helpers for the Direct Camera2 live viewfinder:
 * 1. Computes aspect-preserving fit-center NDC scale so 4:3 RAW previews are never stretched on tall displays.
 * 2. Maps screen tap coordinates into normalized preview-frame coordinates (accounting for digital crop zoom).
 * 3. Rotates portrait UI coordinates into Camera2 SENSOR_INFO_ACTIVE_ARRAY_SIZE coordinates for 0/90/180/270 deg
 *    sensor orientations (including front-camera horizontal mirroring).
 * 4. Computes centered even-aligned linear RAW crop ROIs for 28mm / 35mm / 50mm non-destructive framing.
 */
object CameraCoordinateMapper {

    data class AspectFitScale(val scaleX: Float, val scaleY: Float)

    data class NormPoint(val x: Float, val y: Float)

    fun displayedPreviewAspect(
        bufferWidth: Int,
        bufferHeight: Int,
        sensorOrientation: Int
    ): Float {
        if (bufferWidth <= 0 || bufferHeight <= 0) return 3f / 4f
        val normOrient = ((sensorOrientation % 360) + 360) % 360
        val swapped = normOrient == 90 || normOrient == 270
        val dispW = if (swapped) bufferHeight else bufferWidth
        val dispH = if (swapped) bufferWidth else bufferHeight
        return dispW.toFloat() / dispH.toFloat()
    }

    /**
     * Computes NDC vertex scale (scaleX, scaleY) in (0, 1] so a [-1, 1] quad renders the preview
     * uncropped and unstretched (fit-center letterboxed on pure black).
     */
    fun computeFitCenterScale(
        viewportWidth: Int,
        viewportHeight: Int,
        bufferWidth: Int,
        bufferHeight: Int,
        sensorOrientation: Int
    ): AspectFitScale {
        if (viewportWidth <= 0 || viewportHeight <= 0 || bufferWidth <= 0 || bufferHeight <= 0) {
            return AspectFitScale(1f, 1f)
        }
        val viewAspect = viewportWidth.toFloat() / viewportHeight.toFloat()
        val previewAspect = displayedPreviewAspect(bufferWidth, bufferHeight, sensorOrientation)
        return if (viewAspect > previewAspect) {
            // Viewport is wider than preview -> pillarbox left/right
            AspectFitScale(scaleX = (previewAspect / viewAspect).coerceIn(0.1f, 1f), scaleY = 1f)
        } else {
            // Viewport is taller than preview -> letterbox top/bottom
            AspectFitScale(scaleX = 1f, scaleY = (viewAspect / previewAspect).coerceIn(0.1f, 1f))
        }
    }

    /**
     * Computes NDC vertex scale (scaleX, scaleY) >= 1.0 so a [-1, 1] quad center-crops the preview
     * cleanly to fill any target aspect-ratio viewfinder box (3:4, 2:3, 9:16, 4:5, 1:1) without stretching.
     */
    fun computeCenterCropScale(
        viewportWidth: Int,
        viewportHeight: Int,
        bufferWidth: Int,
        bufferHeight: Int,
        sensorOrientation: Int
    ): AspectFitScale {
        if (viewportWidth <= 0 || viewportHeight <= 0 || bufferWidth <= 0 || bufferHeight <= 0) {
            return AspectFitScale(1f, 1f)
        }
        val viewAspect = viewportWidth.toFloat() / viewportHeight.toFloat()
        val previewAspect = displayedPreviewAspect(bufferWidth, bufferHeight, sensorOrientation)
        return if (viewAspect > previewAspect) {
            // Viewport is wider/shorter than 3:4 (e.g. 4:5 or 1:1) -> crop top & bottom
            AspectFitScale(scaleX = 1f, scaleY = (viewAspect / previewAspect).coerceIn(1f, 4f))
        } else {
            // Viewport is taller/narrower than 3:4 (e.g. 2:3 or 9:16) -> crop left & right
            AspectFitScale(scaleX = (previewAspect / viewAspect).coerceIn(1f, 4f), scaleY = 1f)
        }
    }

    /**
     * Maps a tap (tapX, tapY) inside a center-cropped (viewportWidth x viewportHeight) viewfinder
     * into normalized [0, 1]^2 coordinates inside the underlying full preview frame.
     */
    fun mapViewportTapToPreviewNormCenterCrop(
        tapX: Float,
        tapY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        bufferWidth: Int,
        bufferHeight: Int,
        sensorOrientation: Int,
        zoomFactor: Float = 1.0f
    ): NormPoint? {
        if (viewportWidth <= 0 || viewportHeight <= 0) return null
        if (tapX < 0f || tapX > viewportWidth || tapY < 0f || tapY > viewportHeight) return null
        val scale = computeCenterCropScale(
            viewportWidth, viewportHeight, bufferWidth, bufferHeight, sensorOrientation
        )
        val contentW = viewportWidth * scale.scaleX
        val contentH = viewportHeight * scale.scaleY
        val left = (viewportWidth - contentW) * 0.5f
        val top = (viewportHeight - contentH) * 0.5f
        val rawX = ((tapX - left) / contentW).coerceIn(0f, 1f)
        val rawY = ((tapY - top) / contentH).coerceIn(0f, 1f)
        val z = zoomFactor.coerceAtLeast(1.0f)
        return NormPoint(
            x = ((rawX - 0.5f) / z + 0.5f).coerceIn(0f, 1f),
            y = ((rawY - 0.5f) / z + 0.5f).coerceIn(0f, 1f)
        )
    }

    /**
     * Maps a tap (tapX, tapY) inside a (viewportWidth x viewportHeight) view into normalized [0, 1]^2
     * coordinates inside the fitted preview quad, or returns null if the tap is inside black letterbox bars.
     */
    fun mapViewportTapToPreviewNorm(
        tapX: Float,
        tapY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        bufferWidth: Int,
        bufferHeight: Int,
        sensorOrientation: Int,
        zoomFactor: Float = 1.0f
    ): NormPoint? {
        if (viewportWidth <= 0 || viewportHeight <= 0) return null
        val scale = computeFitCenterScale(
            viewportWidth, viewportHeight, bufferWidth, bufferHeight, sensorOrientation
        )
        val contentW = viewportWidth * scale.scaleX
        val contentH = viewportHeight * scale.scaleY
        val left = (viewportWidth - contentW) * 0.5f
        val top = (viewportHeight - contentH) * 0.5f
        if (tapX < left || tapX > left + contentW || tapY < top || tapY > top + contentH) {
            return null
        }
        val rawX = ((tapX - left) / contentW).coerceIn(0f, 1f)
        val rawY = ((tapY - top) / contentH).coerceIn(0f, 1f)
        val z = zoomFactor.coerceAtLeast(1.0f)
        return NormPoint(
            x = ((rawX - 0.5f) / z + 0.5f).coerceIn(0f, 1f),
            y = ((rawY - 0.5f) / z + 0.5f).coerceIn(0f, 1f)
        )
    }

    /**
     * Maps portrait-upright preview coordinates (normX: left->right, normY: top->bottom) into
     * Camera2 sensor active-array coordinates (sensorX, sensorY) in [0, 1]^2.
     */
    fun mapViewToSensorNorm(
        normX: Float,
        normY: Float,
        sensorOrientation: Int,
        isFrontFacing: Boolean
    ): NormPoint {
        val x = if (isFrontFacing) 1f - normX.coerceIn(0f, 1f) else normX.coerceIn(0f, 1f)
        val y = normY.coerceIn(0f, 1f)
        val normOrient = ((sensorOrientation % 360) + 360) % 360
        return when (normOrient) {
            90 -> NormPoint(x = y, y = 1f - x)
            180 -> NormPoint(x = 1f - x, y = 1f - y)
            270 -> NormPoint(x = 1f - y, y = x)
            else -> NormPoint(x = x, y = y)
        }
    }

    const val DEFAULT_PREVIEW_MAX_LONG_EDGE = 3648

    /**
     * Picks the best SurfaceTexture preview size matching the RAW sensor aspect ratio
     * up to [targetMaxLongEdge] (default 3648px) so 35mm (1.52x) and 50mm (2.17x) digital
     * crops remain razor-sharp on 1080p+ OLED viewfinders.
     */
    fun choosePreviewSize(
        availableSizes: List<Pair<Int, Int>>,
        rawWidth: Int,
        rawHeight: Int,
        targetMaxLongEdge: Int = DEFAULT_PREVIEW_MAX_LONG_EDGE
    ): Pair<Int, Int> {
        if (availableSizes.isEmpty()) return 1920 to 1440
        val targetAspect = if (rawWidth > 0 && rawHeight > 0) {
            rawWidth.toFloat() / rawHeight.toFloat()
        } else {
            4f / 3f
        }
        val aspectMatched = availableSizes.filter { (w, h) ->
            w > 0 && h > 0 && abs((w.toFloat() / h.toFloat()) - targetAspect) < 0.05f
        }
        val pool = aspectMatched.ifEmpty { availableSizes }
        val withinCap = pool.filter { (w, h) -> maxOf(w, h) <= targetMaxLongEdge }
        return if (withinCap.isNotEmpty()) {
            withinCap.maxBy { (w, h) -> w.toLong() * h.toLong() }
        } else {
            pool.minBy { (w, h) -> w.toLong() * h.toLong() }
        }
    }
}
