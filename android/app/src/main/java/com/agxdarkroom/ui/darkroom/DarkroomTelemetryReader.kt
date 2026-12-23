package com.agxdarkroom.ui.darkroom

import android.os.Build
import android.os.PowerManager
import android.os.SystemClock

internal data class DeviceHealthSnapshot(
    val thermalStatusCode: Int,
    val thermalStatusLabel: String,
    val thermalHeadroom: Float,
    val jvmHeapUsedMb: Long,
    val jvmHeapMaxMb: Long
)

internal class DarkroomTelemetryReader(
    private val powerManager: PowerManager?
) {
    @Volatile
    private var lastThermalHeadroomPollMs: Long = 0L

    @Volatile
    private var cachedThermalHeadroom: Float = Float.NaN

    fun readSnapshot(): DeviceHealthSnapshot {
        val (statusCode, statusLabel) = readThermalStatus()
        val headroom = readThermalHeadroom10s()
        val (heapUsed, heapMax) = readJvmHeapMb()
        return DeviceHealthSnapshot(
            thermalStatusCode = statusCode,
            thermalStatusLabel = statusLabel,
            thermalHeadroom = headroom,
            jvmHeapUsedMb = heapUsed,
            jvmHeapMaxMb = heapMax
        )
    }

    private fun readThermalStatus(): Pair<Int, String> {
        val status = try {
            powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        } catch (_: Throwable) {
            PowerManager.THERMAL_STATUS_NONE
        }
        val label = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "Nominal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Light"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
            else -> "Status $status"
        }
        return status to label
    }

    private fun readThermalHeadroom10s(): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Float.NaN
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastThermalHeadroomPollMs < 1100L && !cachedThermalHeadroom.isNaN()) {
            return cachedThermalHeadroom
        }
        return try {
            val h = powerManager?.getThermalHeadroom(10) ?: Float.NaN
            lastThermalHeadroomPollMs = nowMs
            if (!h.isNaN() && h >= 0f) {
                cachedThermalHeadroom = h
                h
            } else {
                cachedThermalHeadroom
            }
        } catch (_: Throwable) {
            cachedThermalHeadroom
        }
    }

    private fun readJvmHeapMb(): Pair<Long, Long> {
        val rt = Runtime.getRuntime()
        val usedMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).coerceAtLeast(0L)
        val maxMb = (rt.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
        return usedMb to maxMb
    }
}
