package com.agxdarkroom.ui.microscope

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.agxdarkroom.nativebridge.MicroscopeSlabData
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

enum class MicroscopeRenderMode(val id: Int, val label: String) {
    CRYSTALS(0, "Crystals"),
    DYE_CLOUDS(1, "Dye clouds")
}

enum class MicroscopeCameraView(val label: String) {
    FREE_3D("3D"),
    TOP("Top"),
    SIDE("Side"),
    ORBIT("Spin")
}

enum class MicroscopeLayerFilter(val id: Int, val label: String) {
    ALL(-1, "All layers"),
    RED(0, "Red (0–3 µm)"),
    GREEN(1, "Green (4–7 µm)"),
    BLUE(2, "Blue (8–11 µm)")
}

/**
 * 60-120 fps OpenGL ES 3.0 Instanced 3D Emulsion Slab Renderer.
 * Uploads the packed 8-float/32-byte SSBO buffer from Vulkan Pass 3B (`microscope_sample.comp`)
 * once per (u, v) sample into a GLES3 VBO and renders all 10k-25k crystals in a single
 * `glDrawArraysInstanced` draw call.
 */
class MicroscopeSlabRenderer(
    private val onScaleBarUpdated: (pxPerMicron: Float, fps: Float) -> Unit
) : GLSurfaceView.Renderer {

    private var crystalProgram = 0
    private var boxProgram = 0

    private var crystalVao = 0
    private var quadVbo = 0
    private var instanceVbo = 0

    private var boxVao = 0
    private var boxVbo = 0
    private var boxVertexCount = 0

    // Uniform locations (crystal program)
    private var uMvpLoc = -1
    private var uCamRightLoc = -1
    private var uCamUpLoc = -1
    private var uPatchSizeLoc = -1
    private var uRenderModeLoc = -1
    private var uLayerFilterLoc = -1
    private var uShowNegativeLoc = -1
    private var uShowUnexposedLoc = -1
    private var uIsMonochromeLoc = -1

    // Uniform locations (wireframe slab box)
    private var uBoxMvpLoc = -1
    private var uBoxShowNegLoc = -1

    private val pendingSlab = AtomicReference<MicroscopeSlabData?>(null)
    @Volatile
    private var lastSlab: MicroscopeSlabData? = null
    @Volatile
    private var activeCrystalCount: Int = 0
    @Volatile
    private var patchWidthUm: Float = 60.0f
    @Volatile
    private var patchHeightUm: Float = 60.0f

    // Interactive camera & filter state (written from UI thread, read/integrated on GL thread)
    @Volatile
    var renderMode: MicroscopeRenderMode = MicroscopeRenderMode.CRYSTALS
    @Volatile
    var cameraView: MicroscopeCameraView = MicroscopeCameraView.FREE_3D
    @Volatile
    var layerFilter: MicroscopeLayerFilter = MicroscopeLayerFilter.ALL
    @Volatile
    var showNegative: Boolean = false
    @Volatile
    var showUnexposed: Boolean = false
    @Volatile
    var isMonochromeStock: Boolean = false
    @Volatile
    var zoomMagnification: Float = 420f // 100x .. 800x

    // Callback invoked on GLThread when RENDERMODE_WHEN_DIRTY needs another frame (Spin orbit or damping)
    @Volatile
    var requestRenderCallback: (() -> Unit)? = null

    private var reusableInstanceBuf: FloatBuffer? = null
    private var reusableInstanceFloats: Int = 0

    // Orbit angles in degrees (pitch 0=Top, 60=dramatic 3D 3/4 view, 88=Side cross-section)
    private val angleLock = Any()
    private var targetYawDeg: Float = -38f
    private var targetPitchDeg: Float = 60f
    private var currentYawDeg: Float = -38f
    private var currentPitchDeg: Float = 60f
    private var currentZoom: Float = 180f

    private var viewportWidth = 1
    private var viewportHeight = 1
    private val fovYDeg = 38f

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val worldOrigin = floatArrayOf(0f, 0f, 0f, 1f)
    private val worldUnitRight = FloatArray(4)
    private val clipOrigin = FloatArray(4)
    private val clipUnitRight = FloatArray(4)

    private var lastFrameNs = 0L
    private var lastHudReportNs = 0L
    private var fpsAccumFrames = 0
    private var fpsAccumNs = 0L
    private var measuredFps = 60f
    private var lastReportedPxPerUm = -1f

    fun submitSlab(slab: MicroscopeSlabData) {
        lastSlab = slab
        pendingSlab.set(slab)
    }

    fun dragOrbit(deltaX: Float, deltaY: Float) {
        synchronized(angleLock) {
            if (cameraView != MicroscopeCameraView.FREE_3D) {
                cameraView = MicroscopeCameraView.FREE_3D
                targetYawDeg = currentYawDeg
                targetPitchDeg = currentPitchDeg
            }
            targetYawDeg += deltaX * 0.35f
            targetPitchDeg = (targetPitchDeg + deltaY * 0.35f).coerceIn(-88f, 88f)
        }
    }

    fun selectCameraView(view: MicroscopeCameraView) {
        synchronized(angleLock) {
            cameraView = view
            when (view) {
                MicroscopeCameraView.FREE_3D -> {
                    targetYawDeg = -38f
                    targetPitchDeg = 60f
                }
                MicroscopeCameraView.TOP -> {
                    targetYawDeg = 0f
                    targetPitchDeg = 0f
                }
                MicroscopeCameraView.SIDE -> {
                    targetYawDeg = 0f
                    targetPitchDeg = 88f
                }
                MicroscopeCameraView.ORBIT -> {
                    // Smoothly reorient to dramatic 3D isometric elevation (30 deg above horizon) without snapping yaw
                    targetYawDeg = currentYawDeg
                    targetPitchDeg = 60f
                }
            }
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // Reset all GL object handles cleanly on EGL context recreation (e.g. Grain -> Photo -> Grain)
        crystalVao = 0
        quadVbo = 0
        instanceVbo = 0
        boxVao = 0
        boxVbo = 0
        activeCrystalCount = 0

        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)

        crystalProgram = buildProgram(CRYSTAL_VS, CRYSTAL_FS)
        uMvpLoc = GLES30.glGetUniformLocation(crystalProgram, "uMvp")
        uCamRightLoc = GLES30.glGetUniformLocation(crystalProgram, "uCamRight")
        uCamUpLoc = GLES30.glGetUniformLocation(crystalProgram, "uCamUp")
        uPatchSizeLoc = GLES30.glGetUniformLocation(crystalProgram, "uPatchSize")
        uRenderModeLoc = GLES30.glGetUniformLocation(crystalProgram, "uRenderMode")
        uLayerFilterLoc = GLES30.glGetUniformLocation(crystalProgram, "uLayerFilter")
        uShowNegativeLoc = GLES30.glGetUniformLocation(crystalProgram, "uShowNegative")
        uShowUnexposedLoc = GLES30.glGetUniformLocation(crystalProgram, "uShowUnexposed")
        uIsMonochromeLoc = GLES30.glGetUniformLocation(crystalProgram, "uIsMonochrome")

        boxProgram = buildProgram(BOX_VS, BOX_FS)
        uBoxMvpLoc = GLES30.glGetUniformLocation(boxProgram, "uMvp")
        uBoxShowNegLoc = GLES30.glGetUniformLocation(boxProgram, "uShowNegative")

        setupCrystalVao()
        setupSlabBoxVao(patchWidthUm, patchHeightUm)
        lastSlab?.let { pendingSlab.set(it) }
        lastFrameNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
        val aspect = viewportWidth.toFloat() / viewportHeight.toFloat()
        Matrix.perspectiveM(projMatrix, 0, fovYDeg, aspect, 1.0f, 650.0f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val nowNs = System.nanoTime()
        val dtSec = if (lastFrameNs > 0L) {
            ((nowNs - lastFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        } else {
            1f / 60f
        }
        lastFrameNs = nowNs

        fpsAccumFrames++
        fpsAccumNs += (dtSec * 1_000_000_000f).toLong()
        if (fpsAccumNs >= 400_000_000L) {
            measuredFps = fpsAccumFrames * 1_000_000_000f / fpsAccumNs.coerceAtLeast(1L)
            fpsAccumFrames = 0
            fpsAccumNs = 0L
        }

        // Upload newly sampled slab VBO once per (u, v) change
        val slab = pendingSlab.getAndSet(null)
        if (slab != null && slab.ok) {
            uploadSlabToVbo(slab)
        }

        // Integrate smooth camera orientation & zoom
        val yawDeg: Float
        val pitchDeg: Float
        val zoom: Float
        val needsNextFrame: Boolean
        synchronized(angleLock) {
            val view = cameraView
            val isSpinning = view == MicroscopeCameraView.ORBIT
            if (isSpinning) {
                // Slow showcase turntable rotation (~15 deg/sec) around vertical Z axis
                targetYawDeg = (targetYawDeg + 15f * dtSec) % 360f
            }
            val smooth = (1f - kotlin.math.exp((-10f * dtSec).toDouble()).toFloat()).coerceIn(0.05f, 1f)
            val targetZoom = zoomMagnification.coerceIn(100f, 800f)
            currentYawDeg += (targetYawDeg - currentYawDeg) * smooth
            currentPitchDeg += (targetPitchDeg - currentPitchDeg) * smooth
            currentZoom += (targetZoom - currentZoom) * smooth
            val yawDiff = kotlin.math.abs(targetYawDeg - currentYawDeg)
            val pitchDiff = kotlin.math.abs(targetPitchDeg - currentPitchDeg)
            val zoomDiff = kotlin.math.abs(targetZoom - currentZoom)
            if (!isSpinning && yawDiff <= 0.05f && pitchDiff <= 0.05f && zoomDiff <= 0.25f) {
                currentYawDeg = targetYawDeg
                currentPitchDeg = targetPitchDeg
                currentZoom = targetZoom
                needsNextFrame = false
            } else {
                needsNextFrame = true
            }
            yawDeg = currentYawDeg
            pitchDeg = currentPitchDeg
            zoom = currentZoom
        }

        // Background: pure OLED black in positive view, subtle dark backlit orange-amber lightbox in negative view
        val neg = showNegative
        if (neg) {
            GLES30.glClearColor(0.09f, 0.055f, 0.03f, 1.0f)
        } else {
            GLES30.glClearColor(0.0f, 0.0f, 0.0f, 1.0f)
        }
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        // Compute orbital camera position & orthonormal right/up billboard vectors
        // pitch=0 -> Top view looking from +Z down to -Z; pitch=88 -> Side cross-section along +Y/-Y
        val camDist = (44000f / zoom).coerceIn(36f, 380f)
        val yawRad = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitchRad = Math.toRadians(pitchDeg.toDouble()).toFloat()

        // Start from +Z (Top view) and tilt down by pitchRad around X, then orbit around Z by yawRad
        val horizontalR = camDist * sin(pitchRad)
        val eyeX = horizontalR * sin(yawRad)
        val eyeY = -horizontalR * cos(yawRad)
        val eyeZ = camDist * cos(pitchRad)

        // Up vector stays smooth across pitch=0 (Top) and pitch=88 (Side)
        val upX: Float
        val upY: Float
        val upZ: Float
        if (kotlin.math.abs(pitchDeg) < 1.5f) {
            upX = -sin(yawRad)
            upY = cos(yawRad)
            upZ = 0f
        } else {
            val ux = -cos(pitchRad) * sin(yawRad)
            val uy = cos(pitchRad) * cos(yawRad)
            val uz = sin(pitchRad)
            upX = ux
            upY = uy
            upZ = uz
        }

        Matrix.setLookAtM(viewMatrix, 0, eyeX, eyeY, eyeZ, 0f, 0f, 0f, upX, upY, upZ)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        // Extract camera right & up from viewMatrix rows (column-major storage!)
        val camRightX = viewMatrix[0]
        val camRightY = viewMatrix[4]
        val camRightZ = viewMatrix[8]
        val camUpX = viewMatrix[1]
        val camUpY = viewMatrix[5]
        val camUpZ = viewMatrix[9]

        // Compute physically exact pixels-per-micron at the 3D slab center (0,0,0) directly from mvpMatrix
        worldUnitRight[0] = camRightX
        worldUnitRight[1] = camRightY
        worldUnitRight[2] = camRightZ
        worldUnitRight[3] = 1.0f
        Matrix.multiplyMV(clipOrigin, 0, mvpMatrix, 0, worldOrigin, 0)
        Matrix.multiplyMV(clipUnitRight, 0, mvpMatrix, 0, worldUnitRight, 0)

        val pxPerMicron = if (kotlin.math.abs(clipOrigin[3]) > 1e-5f && kotlin.math.abs(clipUnitRight[3]) > 1e-5f) {
            val ndcDx = (clipUnitRight[0] / clipUnitRight[3]) - (clipOrigin[0] / clipOrigin[3])
            val ndcDy = (clipUnitRight[1] / clipUnitRight[3]) - (clipOrigin[1] / clipOrigin[3])
            val dxPx = ndcDx * 0.5f * viewportWidth.toFloat()
            val dyPx = ndcDy * 0.5f * viewportHeight.toFloat()
            kotlin.math.hypot(dxPx.toDouble(), dyPx.toDouble()).toFloat().coerceAtLeast(0.1f)
        } else {
            val visibleHeightUm = 2.0f * camDist * tan(Math.toRadians(fovYDeg * 0.5)).toFloat()
            if (visibleHeightUm > 1e-3f) viewportHeight.toFloat() / visibleHeightUm else 4.8f
        }

        // Throttle HUD callback to ~20 Hz (50 ms) and only when scale actually changes (no idle spam!)
        if (nowNs - lastHudReportNs >= 50_000_000L &&
            kotlin.math.abs(pxPerMicron - lastReportedPxPerUm) > 0.04f
        ) {
            lastHudReportNs = nowNs
            lastReportedPxPerUm = pxPerMicron
            onScaleBarUpdated(pxPerMicron, measuredFps)
        }

        // 1. Draw 60x60x11 um wireframe emulsion slab + Z-layer guides
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(true)
        GLES30.glUseProgram(boxProgram)
        GLES30.glUniformMatrix4fv(uBoxMvpLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniform1i(uBoxShowNegLoc, if (neg) 1 else 0)
        GLES30.glBindVertexArray(boxVao)
        GLES30.glLineWidth(2.0f)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, boxVertexCount)
        GLES30.glBindVertexArray(0)

        // 2. Draw all 10k-25k crystals/dye clouds in ONE instanced GLES3 draw call
        val count = activeCrystalCount
        if (count > 0) {
            val mode = renderMode
            if (mode == MicroscopeRenderMode.DYE_CLOUDS) {
                GLES30.glDepthMask(false)
                GLES30.glEnable(GLES30.GL_BLEND)
                if (neg) {
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                } else {
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
                }
            } else {
                GLES30.glDepthMask(true)
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            }

            GLES30.glUseProgram(crystalProgram)
            GLES30.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMatrix, 0)
            GLES30.glUniform3f(uCamRightLoc, camRightX, camRightY, camRightZ)
            GLES30.glUniform3f(uCamUpLoc, camUpX, camUpY, camUpZ)
            GLES30.glUniform2f(uPatchSizeLoc, patchWidthUm, patchHeightUm)
            GLES30.glUniform1i(uRenderModeLoc, mode.id)
            GLES30.glUniform1i(uLayerFilterLoc, layerFilter.id)
            GLES30.glUniform1i(uShowNegativeLoc, if (neg) 1 else 0)
            GLES30.glUniform1i(uShowUnexposedLoc, if (showUnexposed) 1 else 0)
            GLES30.glUniform1i(uIsMonochromeLoc, if (isMonochromeStock) 1 else 0)

            GLES30.glBindVertexArray(crystalVao)
            GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count)
            GLES30.glBindVertexArray(0)
            GLES30.glDepthMask(true)
        }

        // Under RENDERMODE_WHEN_DIRTY, keep driving frames strictly while Spin is active or damping settles
        if (needsNextFrame) {
            requestRenderCallback?.invoke()
        }
    }

    private fun uploadSlabToVbo(slab: MicroscopeSlabData) {
        val count = slab.crystalCount
        activeCrystalCount = count
        val pw = slab.patchWidthUm.coerceAtLeast(10f)
        val ph = slab.patchHeightUm.coerceAtLeast(10f)
        if (kotlin.math.abs(pw - patchWidthUm) > 0.5f || kotlin.math.abs(ph - patchHeightUm) > 0.5f) {
            patchWidthUm = pw
            patchHeightUm = ph
            setupSlabBoxVao(pw, ph)
        }
        if (count <= 0) return

        // Reuse one persistent DirectByteBuffer across minimap drags (zero 800 KB per-drag churn — P1 #24)
        val neededFloats = slab.crystalsPacked.size
        val buf = if (reusableInstanceBuf != null && reusableInstanceFloats >= neededFloats) {
            reusableInstanceBuf!!
        } else {
            val allocated = ByteBuffer.allocateDirect(neededFloats * Float.SIZE_BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            reusableInstanceBuf = allocated
            reusableInstanceFloats = neededFloats
            allocated
        }
        buf.clear()
        buf.put(slab.crystalsPacked, 0, neededFloats)
        buf.flip()

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            neededFloats * Float.SIZE_BYTES,
            buf,
            GLES30.GL_DYNAMIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun setupCrystalVao() {
        val vaos = IntArray(1)
        val vbos = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, vbos, 0)
        crystalVao = vaos[0]
        quadVbo = vbos[0]
        instanceVbo = vbos[1]

        val quadData = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )
        val quadBuf = ByteBuffer.allocateDirect(quadData.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(quadData); position(0) }

        GLES30.glBindVertexArray(crystalVao)

        // Attribute 0: per-vertex billboard corner (-1..1, -1..1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quadData.size * 4, quadBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 2 * 4, 0)
        GLES30.glVertexAttribDivisor(0, 0)

        // Attributes 1 & 2: per-instance packed crystal (32-byte stride)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVbo)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, MicroscopeSlabData.STRIDE_BYTES, 0)
        GLES30.glVertexAttribDivisor(1, 1)

        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, MicroscopeSlabData.STRIDE_BYTES, 16)
        GLES30.glVertexAttribDivisor(2, 1)

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun setupSlabBoxVao(wUm: Float, hUm: Float) {
        if (boxVao == 0) {
            val vaos = IntArray(1)
            val vbos = IntArray(1)
            GLES30.glGenVertexArrays(1, vaos, 0)
            GLES30.glGenBuffers(1, vbos, 0)
            boxVao = vaos[0]
            boxVbo = vbos[0]
        }

        val hx = wUm * 0.5f
        val hy = hUm * 0.5f
        val zBot = -5.5f // 0 um (Red base)
        val zMid1 = -2.0f // 3.5 um (Red/Green boundary)
        val zMid2 = 2.0f  // 7.5 um (Green/Blue boundary)
        val zTop = 5.5f   // 11 um (Blue lens surface)

        val verts = ArrayList<Float>(120)
        fun addLine(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, alpha: Float) {
            verts.add(x0); verts.add(y0); verts.add(z0); verts.add(alpha)
            verts.add(x1); verts.add(y1); verts.add(z1); verts.add(alpha)
        }
        fun addRect(z: Float, alpha: Float) {
            addLine(-hx, -hy, z, hx, -hy, z, alpha)
            addLine(hx, -hy, z, hx, hy, z, alpha)
            addLine(hx, hy, z, -hx, hy, z, alpha)
            addLine(-hx, hy, z, -hx, -hy, z, alpha)
        }

        // Outer box top & bottom + 4 vertical pillars
        addRect(zBot, 0.36f)
        addRect(zTop, 0.42f)
        addLine(-hx, -hy, zBot, -hx, -hy, zTop, 0.30f)
        addLine(hx, -hy, zBot, hx, -hy, zTop, 0.30f)
        addLine(hx, hy, zBot, hx, hy, zTop, 0.30f)
        addLine(-hx, hy, zBot, -hx, hy, zTop, 0.30f)

        // Subtle internal Z-stratum separator rectangles (3.5 um and 7.5 um)
        addRect(zMid1, 0.14f)
        addRect(zMid2, 0.14f)

        boxVertexCount = verts.size / 4
        val arr = FloatArray(verts.size) { verts[it] }
        val buf = ByteBuffer.allocateDirect(arr.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(arr); position(0) }

        GLES30.glBindVertexArray(boxVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, boxVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, arr.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 4 * 4, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun buildProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        return shader
    }

    companion object {
        private const val CRYSTAL_VS = """#version 300 es
            precision highp float;

            layout(location = 0) in vec2 aQuadPos;
            layout(location = 1) in vec4 aPosRadius; // xUm, yUm, zUm, radiusUm
            layout(location = 2) in vec4 aMeta;      // layerIndex, exposedFlag, dyeOpacity, stratumIndex

            uniform mat4 uMvp;
            uniform vec3 uCamRight;
            uniform vec3 uCamUp;
            uniform vec2 uPatchSize;
            uniform int uRenderMode;      // 0=Crystals, 1=Dye clouds
            uniform int uLayerFilter;     // -1=All, 0=Red, 1=Green, 2=Blue
            uniform int uShowNegative;
            uniform int uShowUnexposed;
            uniform int uIsMonochrome;

            out vec2 vQuadUv;
            out vec3 vBaseColor;
            out float vAlpha;
            out float vIsUnexposed;
            out float vMode;

            void main() {
                int layer = int(aMeta.x + 0.5);
                bool exposed = aMeta.y > 0.5;
                float dyeOp = clamp(aMeta.z, 0.0, 1.0);

                // Filter out hidden layers or unexposed crystals at vertex stage (0 fragment cost)
                if ((uLayerFilter >= 0 && layer != uLayerFilter) || (!exposed && uShowUnexposed == 0)) {
                    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
                    vQuadUv = vec2(0.0);
                    vBaseColor = vec3(0.0);
                    vAlpha = 0.0;
                    vIsUnexposed = 0.0;
                    vMode = 0.0;
                    return;
                }

                // Center slab around (0, 0, 0) in physical microns (60 x 60 x 11 um)
                vec3 center = vec3(
                    aPosRadius.x - uPatchSize.x * 0.5,
                    -(aPosRadius.y - uPatchSize.y * 0.5),
                    aPosRadius.z - 5.5
                );

                float physR = max(aPosRadius.w, 0.22);
                float billboardR = (uRenderMode == 1 && exposed)
                    ? max(physR * 4.4, 0.95)
                    : max(physR * 1.45, 0.30);

                vec3 worldPos = center + (uCamRight * aQuadPos.x + uCamUp * aQuadPos.y) * billboardR;
                gl_Position = uMvp * vec4(worldPos, 1.0);

                vQuadUv = aQuadPos;
                vIsUnexposed = exposed ? 0.0 : 1.0;
                vMode = float(uRenderMode);

                if (!exposed) {
                    vBaseColor = vec3(0.76, 0.80, 0.88);
                    vAlpha = 0.34;
                } else if (uIsMonochrome == 1) {
                    vBaseColor = (uShowNegative == 1) ? vec3(0.68, 0.70, 0.75) : vec3(0.92, 0.93, 0.96);
                    vAlpha = (uRenderMode == 1) ? clamp(0.14 + dyeOp * 0.32, 0.08, 0.50) : clamp(0.65 + dyeOp * 0.35, 0.55, 1.0);
                } else if (uShowNegative == 1) {
                    // Authentic C-41 subtractive dye colors (Red->Cyan, Green->Magenta, Blue->Yellow)
                    if (layer == 0) vBaseColor = vec3(0.13, 0.83, 0.93);
                    else if (layer == 1) vBaseColor = vec3(0.96, 0.45, 0.71);
                    else vBaseColor = vec3(0.98, 0.80, 0.09);
                    vAlpha = (uRenderMode == 1) ? clamp(0.10 + dyeOp * 0.26, 0.06, 0.42) : clamp(0.72 + dyeOp * 0.28, 0.65, 1.0);
                } else {
                    // Positive emulsion sensitivity RGB layers (Red base 0-3, Green mid 4-7, Blue lens 8-11)
                    if (layer == 0) vBaseColor = vec3(1.00, 0.31, 0.36);
                    else if (layer == 1) vBaseColor = vec3(0.20, 0.85, 0.60);
                    else vBaseColor = vec3(0.30, 0.56, 1.00);
                    vAlpha = (uRenderMode == 1) ? clamp(0.09 + dyeOp * 0.24, 0.06, 0.38) : clamp(0.72 + dyeOp * 0.28, 0.65, 1.0);
                }
            }
        """

        private const val CRYSTAL_FS = """#version 300 es
            precision highp float;

            in vec2 vQuadUv;
            in vec3 vBaseColor;
            in float vAlpha;
            in float vIsUnexposed;
            in float vMode;

            out vec4 fragColor;

            void main() {
                float r2 = dot(vQuadUv, vQuadUv);
                if (r2 > 1.0) discard;

                if (vMode > 0.5 && vIsUnexposed < 0.5) {
                    // Soft overlapping Gaussian dye cloud
                    float g = exp(-2.7 * r2) * (1.0 - r2);
                    fragColor = vec4(vBaseColor, vAlpha * g);
                } else {
                    // Crisp 3D shaded silver-halide micro-crystal sphere
                    float nz = sqrt(max(0.0, 1.0 - r2));
                    vec3 normal = normalize(vec3(vQuadUv.x, vQuadUv.y, nz));
                    vec3 lightDir = normalize(vec3(-0.45, 0.55, 0.70));
                    float diff = max(dot(normal, lightDir), 0.0);
                    vec3 halfVec = normalize(lightDir + vec3(0.0, 0.0, 1.0));
                    float spec = pow(max(dot(normal, halfVec), 0.0), 22.0) * 0.42;
                    float rim = pow(1.0 - nz, 2.0) * 0.18;
                    vec3 shaded = vBaseColor * (0.38 + 0.68 * diff) + vec3(spec + rim);
                    float edgeAa = smoothstep(1.0, 0.84, r2);
                    fragColor = vec4(shaded, vAlpha * edgeAa);
                }
            }
        """

        private const val BOX_VS = """#version 300 es
            precision highp float;
            layout(location = 0) in vec4 aPosAlpha;
            uniform mat4 uMvp;
            out float vAlpha;
            void main() {
                gl_Position = uMvp * vec4(aPosAlpha.xyz, 1.0);
                vAlpha = aPosAlpha.w;
            }
        """

        private const val BOX_FS = """#version 300 es
            precision highp float;
            uniform int uShowNegative;
            in float vAlpha;
            out vec4 fragColor;
            void main() {
                vec3 col = (uShowNegative == 1) ? vec3(0.95, 0.74, 0.52) : vec3(0.88, 0.90, 0.96);
                fragColor = vec4(col, vAlpha);
            }
        """
    }
}
