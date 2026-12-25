package com.agxdarkroom.ui.camera

/**
 * The 3 states of the fixed-height Dynamic Morphing Deck directly above the shutter row.
 */
enum class CameraDeckMode {
    /** Centered focal-length capsule + right-aligned 4-dot Quick Controls button. */
    DEFAULT,

    /** Expanded centered Quick Controls capsule (Settings, Date, Exposure, Grid, Close). */
    QUICK_CONTROLS,

    /** Full-bleed horizontally scrollable 56x56dp film stock thumbnail strip. */
    FILM_STRIP
}

/**
 * Floating frosted sub-bars anchored cleanly at the bottom of the viewfinder canvas.
 */
enum class CameraSubBar {
    NONE,
    LENS,
    DATE,
    EXPOSURE
}

/**
 * Tabs inside the Exposure & Camera Controls sub-bar (replaces "Pro 3A").
 */
enum class ExposureControlTab {
    EV,
    ISO,
    SHUTTER,
    FOCUS
}
