package com.agxdarkroom.ui.camera

/**
 * Active top-bar pill state (lives strictly inside the top bar above the preview — never on the preview!).
 */
enum class TopBarPillMode {
    /** Default minimal right-aligned 4 icons (Flash, Ratio, Lens, Film). */
    NONE,

    /** Expanded in-bar Flash selector pill (Off, Auto, Always On). */
    FLASH,

    /** Expanded in-bar Aspect Ratio selector pill (3:4, 2:3, 9:16, 4:5, 1:1). */
    ASPECT_RATIO
}

/**
 * All 4 modes of the unified Bottom Deck directly above the shutter row (never on the preview!).
 */
enum class CameraDeckMode {
    /** Spacious 50dp focal capsule (slide across to expand zoom slider) + right 46dp 4-dot button. */
    DEFAULT,

    /** 52dp expanded capsule unrolled leftward from the 4-dot button (Settings, Date, Timer, EV, ISO, Shutter, Focus, Reset, ×). */
    QUICK_CONTROLS,

    /** 52dp lens selector pill + caption (toggled from top Lens icon — opens cleanly in bottom deck!). */
    LENS,

    /** Full-bleed film thumbnail strip + stock name & View original toggle in bottom deck (never on preview!). */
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
