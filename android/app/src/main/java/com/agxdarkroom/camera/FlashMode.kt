package com.agxdarkroom.camera

enum class FlashMode(val prefKey: String) {
    OFF("off"),
    AUTO("auto"),
    ON("on");

    fun next(manualExposureEnabled: Boolean): FlashMode = when {
        manualExposureEnabled -> if (this == ON) OFF else ON
        this == OFF -> AUTO
        this == AUTO -> ON
        else -> OFF
    }

    companion object {
        fun fromPrefKey(key: String?): FlashMode = entries.firstOrNull { it.prefKey == key } ?: OFF
    }
}
