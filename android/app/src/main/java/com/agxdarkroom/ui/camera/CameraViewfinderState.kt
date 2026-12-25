package com.agxdarkroom.ui.camera

/**
 * Active top-bar pill state (lives strictly inside the top bar above the preview — never on the preview!).
 */
enum class TopBarPillMode {
    /** Default minimal right-aligned 2 icons (Flash, Aspect Ratio). */
    NONE,

    /** Expanded in-bar Flash selector pill (Off, Auto, Always On). */
    FLASH,

    /** Expanded in-bar Aspect Ratio selector pill (3:4, 2:3, 9:16, 4:5, 1:1). */
    ASPECT_RATIO
}

/**
 * All 5 modes of the unified Bottom Deck directly above the shutter row (never on the preview!):
 * - DEFAULT: Left unified Film/Optics button + center focal pill + right 4-dot Quick Controls button.
 * - CREATIVE_MENU: Left button smoothly expands rightward into centered capsule (Film Stock, Lens Optics, ×).
 * - QUICK_CONTROLS: Right 4-dot button smoothly expands leftward into centered capsule (Grid, Date, Timer, EV, ISO, Shutter, Focus, Reset, ×).
 * - LENS: 52dp lens selector pill + caption (opened from left Creative capsule).
 * - FILM_STRIP: Live-moving GPU LUT-graded film thumbnail strip + stock name & View original (opened from left Creative capsule).
 */
enum class CameraDeckMode {
    DEFAULT,
    CREATIVE_MENU,
    QUICK_CONTROLS,
    LENS,
    FILM_STRIP
}

/**
 * Active in-pill editor replacing the Quick Controls items inside the EXACT same 52dp expanded capsule.
 */
enum class ExpandedPillTool {
    MENU,
    DATE,
    TIMER,
    EV,
    ISO,
    SHUTTER,
    FOCUS
}
