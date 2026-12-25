package com.agxdarkroom.ui.camera

/**
 * The 3 top-level states of the fixed-height Dynamic Morphing Deck directly above the shutter row.
 */
enum class CameraDeckMode {
    /** Centered focal-length capsule (slide across to expand zoom slider) + right-aligned 4-dot button. */
    DEFAULT,

    /** Expanded capsule unrolled leftward from the 4-dot button (Settings, Date, Timer, EV, ISO, Shutter, Focus, Reset, ×). */
    QUICK_CONTROLS,

    /** Full-bleed horizontally scrollable 56x56dp film stock thumbnail strip. */
    FILM_STRIP
}

/**
 * Active in-pill editor replacing the Quick Controls items inside the EXACT same 46dp expanded capsule
 * (never opens a separate floating modal on the preview!).
 */
enum class ExpandedPillTool {
    /** Root expanded Quick Controls toolbar (Settings, Date, Timer, EV, ISO, Shutter, Focus, Reset). */
    MENU,
    DATE,
    TIMER,
    EV,
    ISO,
    SHUTTER,
    FOCUS
}
