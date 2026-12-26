# Changelog

All notable changes to **Strata** will be documented in this file.

## [v0.2.0] — The One UI 9 Overhaul

### Centralized One UI 9 Design System (`StrataTheme`)
- **Semantic Theme & Insets:** Replaced scattered Material 3 colors/cards with centralized `StrataTheme` (`StrataColors`, `StrataShapes`, `StrataMotion`, `StrataTypography`, `StrataSpacing`) and shared edge-to-edge safe bottom clearance helpers (`strataSafeBottomInsetDp` / `strataSafeBottomPadding`) so controls, sheets, grids, and bottom-anchored popups clear Samsung's gesture navigation bar cleanly on any screen aspect ratio.
- **Cohesive Motion Language:** Unified same-Y-axis horizontal pill expansions (`sameYHorizontalPillTransition`), static pill selection highlights (zero noisy double-animations on entrance), and critically damped zero-overshoot layout springs.

### Camera Viewfinder Overhaul
- **Dynamic Samsung One UI 9 Layout:** Compact `40dp` top bar (Flash + Aspect Ratio only), top-anchored dynamic preview across 5 aspect ratios (`3:4`, `2:3`, `9:16`, `4:5`, `1:1`, with tall `9:16` full-bleed behind translucent overlays), and a pure-black dynamic bottom control zone with zero overlap on `3:4`.
- **Unified Bottom Morphing Deck & Live GPU Film Strip:**
  - Unified left Film/Optics circular button expanding into a centered capsule (`Film Stock` 35mm strip icon, `Lens Optics` multi-element lens icon, `×` Close), balanced with the right 4-dot Quick Controls capsule (`Grid Lines`, `Date`, `Timer`, `EV`, `ISO`, `Shutter`, `Focus`, scoped `Reset`, `×` Close).
  - **Live-Moving GPU Film Stock Thumbnails:** Single-pass multi-viewport `GL_RGBA8` offscreen FBO atlas (`96×576`, ping-pong Bitmaps, throttled ~20fps only while open, tile-discard `glClear` + `GL_PACK_ALIGNMENT=1` for Adreno & Xclipse safety) rendering all 6 Vulkan-baked 33³ LUTs live in real time.
  - Slide-to-expand precision zoom ruler (`14/23–50mm`) with in-place crossfade on close, live on-preview Quartz Date LED imprint (simplified to `On`/`Off` + Format using real capture date), Shutter Timer (`Off`/`2s`/`5s`/`10s`), symmetrical One UI dual-arrows Flip Camera icon, and smooth `360ms` thumbnail-origin Camera ↔ Film Roll transition backed by non-blocking Camera2 teardown.

### Film Roll, Recycle Bin, Standalone Photo Viewer & Crash Safeguards
- **Film Roll & Recycle Bin (`Room v8 → v9` Additive Migration):** Centered minimal header, `1` to `6` column dynamic pinch-to-zoom date-grouped grid, Favorites (reusing `isPinned` with subtle white tile heart + `Favorites Only` filter), and 30-day recoverable **Recycle Bin** (`deletedAtMs` soft-delete column, `Recycle Bin` with trash icon under `Favorites Only`, Empty Recycle bin, and `Restore` / `Delete` viewer pill).
- **Standalone Full-Screen One UI 9 Photo Viewer (`AgxRoute.PHOTO_VIEWER` + `FilmRollViewModel`):** Promoted the viewer to a first-class navigation destination so pressing Back from Darkroom returns directly to the edited photo in the viewer without replaying grid-open animations. Features tile-origin expanding open/close transitions from the grid, a unified top-right capsule pill (`RAW | POS | NEG | ⋮` expanding strictly along the same Y-axis to `FilmStock · Lens · Details · ×`), two-tier RAM + **atomic 200 MB LRU disk preview cache** (`cacheDir/preview_cache/`, keyed by `(photoId, viewMode, recipeHash)` and pruned on permanent delete), unified draggable `HorizontalPager` sliding both photo and push-up **Details & EXIF** together, live-scrubbing centered filmstrip, and in-place inline Film Stock & Lens bars with square center-cropped thumbnails.
- **Shared One UI 9 `Save | Export` Popup Dialog:** Unified bottom-anchored popup shared across both Darkroom and Film Roll Photo Viewer with a centered **`Save | Export`** segmented pill:
  - **Save (to Strata Gallery):** **Quick Develop** (*Hybrid Engine*) and **Studio Develop** (*Full Monte Carlo Physics Engine*).
  - **Export (to Phone Gallery/Downloads):** **Quick Develop** (*Hybrid Engine*), **Studio Develop** (*Full Monte Carlo Physics Engine*), and **Original DNG** (*Unprocessed 16-bit RAW copy*, Export tab only).
- **Redesigned Sheets & Local Crash Recovery:** Clean white-accent `AutoPurgeSheet`, minimal `AboutStrataSheet` displaying Strata's native app launcher icon, and global `StrataCrashReporter` + isolated `:crash_recovery` `CrashActivity` with `runCatching` non-fatal error boundaries across DNG decode, EXIF, I/O, and export paths.

### Darkroom Editor Overhaul
- **Borderless Pure-Black Control Deck & 5-Tab Icon-Only Bottom Nav:** Replaced legacy grey control cards and stacked Material pills with a borderless pure-black One UI 9 layout driven by 5 evenly spaced icon-only tabs (**Crop & Straighten**, **Stocks & Optics**, **Color & Light** [default], **Physics**, and **3D Grain Microscope**), dynamic `Modifier.weight(1f)` photo stage, and generous safe gesture-bar clearance.
- **Minimal Top Bar & Fixed-Center Scrolling Tick Rulers:** Top bar features `<` Back, Split Compare (`<|>`), centered **`RAW | POS | NEG`** segmented pill, Save/Export icon button, and `⋮` overflow menu (`Telemetry HUD`, `Import DNG…`, `About Strata`). All numeric sliders use mechanical fixed-center scrolling tick-mark rulers (`OneUiTickRuler`) with haptic detents and double-tap reset.
- **Interactive Crop, Focal Zoom, Inside-Box Pan & Auto-Center Refit:** Full-canvas draggable 4-corner brackets, 4 mid-edge handles, and immediate inside-box drag across uncropped frames for `Original`, `Free`, `3:4`, `2:3`, `4:5`, `1:1`, and `9:16` plus a focal-length zoom capsule (`23mm | 28mm | 35mm | 50mm`), Rotate 90°, Flip Horizontal, and Straighten (`-45°..+45°`). Exiting the Crop tab smoothly auto-centers and scales the cropped region to fill the photo canvas across Normal, Split Compare, RAW Peek, and MC Emergence views.
- **Full-Frame "Darkroom Tray Emergence" MC Development Animation:** Replaced raw partial RGB buffer flashes during Full-Res Monte Carlo renders (including **Studio Develop** in both Save and Export) with a 3-stage chemical emergence curve driven by real Vulkan chunk progress (`0%→25%` blurred orange-mask NEG bath, `25%→85%` organic full-frame density & saturation emergence, `85%→100%` fixer sharpen, and a `400 ms` crystallization crossfade into true MC grain) paired with a compact `Developing · {percent}%` filling progress bar pill and cancel button.
- **Hold-to-Compare RAW, Revert & Compact Telemetry HUD:** Unified canvas gesture handling so long-pressing anywhere on the photo smoothly reveals original RAW without gesture conflicts; added a one-tap **Revert** pill (resets all edits while preserving the shot's film stock, lens profile, and focal framing), cleaner `Halation` / `Grain` labels, `+50%` boosted optical **Vignette**, fixed Pass 3 cache pre-warm order (`neutralCompareBitmap` warmed before initial Hybrid render so Pass 4 edits hit `Pass 3 Cache: HIT`), and a compact native-font **Detailed Telemetry HUD** showing Device/GPU/Vulkan version, DNG EXIF, active crop MP & crystals, per-pass `VkQuery` timings, GPU submits, and live 2s thermal/JVM heap health.

### 3D Grain Microscope Overhaul
- **Unobstructed Inspector Stage:** Replaced the floating Material card with a full-bleed interactive 3D emulsion canvas, minimal top bar (`<` Back, `Photo | 3D Grain` segmented pill, collapsible `ⓘ` micron depth legend toggle), interactive full-frame bottom-right mini-map with draggable sampling crosshair, and smooth deep-pinch (`>60×`) auto-entry from any Darkroom tab.
- **Borderless Control Deck, Turntable Spin & Physically Exact Scale Bar:** Fixed-center Magnification tick ruler, `Crystals | Dye Clouds` toggle, `3D | Top | Side | Spin` camera presets (3D isometric `60°` pitch / `-38°` yaw + continuous slow turntable `Spin` that cleanly yields to manual orbit), emulsion layer filter dots (`All` + `B/G/R`), `CMY Neg` / `Unexposed` toggles, and a projection-matrix-calibrated optical `µm` scale bar (visible only in `3D Grain` mode).

## [v0.1.2] — The Point-and-Shoot Update

### New Film Stock, Vintage Plastic Lens & Physical Quartz Date Stamp
- **Fujifilm Superia X-TRA 400 (`SUPERIA_400`):** Added authentic 90s/2000s consumer C-41 daylight (`5500K`) stock with punchier midtone contrast, grittier grain (`12.08B` crystal anchor), warm/rosy flash skin highlights, and Fuji's cool green-cyan underexposed shadow character — calibrated to `0 EV → sRGB ~118`, `E = 0` true black `0.0`, `halationParams.x = 1.14`, and Hybrid-vs-MC density RMSE `0.0072`.
- **30mm f/10 Plastic Disposable Lens (`Disposable30`):** Added a Snell's-law ray-traced uncoated single-element PMMA meniscus lens profile (fixed `f/10`, heavy natural vignetting, soft corners, mild barrel distortion, mild lateral CA), auto-paired with **Superia X-TRA 400**.
- **Physical Quartz Date Stamp (Body-Level — All Film Stocks):** Added `date_stamp.comp` injecting optically lenslet-blurred 7-segment red-orange LED digits into the linear ACEScg buffer **before Pass 2 (Halation) and Pass 3 (Emulsion)** at a minilab-safe `~4.5–5%` upright bottom-right inset across all 4 rotations — naturally halating, picking up real silver halide grain, and developing as glowing white/silver on **Tri-X 400**. Supports `Off` (default), `Capture Date` (DNG `DateTimeOriginal` EXIF), and `Retro Year` (real capture month/day + customizable year `'94/'98/'01/'04/'08` or `1970–2099`) in `'YY MM DD`, `MM DD 'YY`, and `DD MM 'YY` formats from both the Camera body and Darkroom.

### Pass 1.5 Optics Fix & Live Viewfinder Polish
- **Fixed Darkroom Preview Center Red-Ring Halo (`lens_core.comp`):** Eliminated the faint reddish-magenta circular halo seen on dark night shots in `PROXY_2MP` Darkroom preview by replacing the mismatched 1-tap/4-tap LMS noise-rectifying branch with strictly non-negative convex AP1 chief-ray + PSF evaluation (`PROXY_2MP` vs `FULL_RES` parity verified at `dR/G ≤ 0.0003`).
- **Cleaner Live Camera Viewfinder (`Camera2RawController.kt`, `bake_lut3d.comp`):** Disabled Samsung ISP edge sharpening (`EDGE_MODE_OFF`) while keeping `NOISE_REDUCTION_MODE_FAST` on repeating preview requests (RAW capture untouched), capped 4:3 preview buffers at `1920` (`1440` fallback) to eliminate `>2×` non-mipmapped OES aliasing, and refactored `bake_lut3d.comp` into a display-referred 33³ LUT that preserves each stock's palette while keeping shadows open and noise-free (`dOut/dIn ~1.0×`).
- **Dynamic `23mm` (`1.0×`) Viewfinder Default:** Rear `1x` viewfinder now defaults to native `23mm` (`1.0×`) on first launch and dynamically remembers the last focal preset (`23/28/35/50mm`) or pinch zoom across launches (`VaultPreferences.activeCropFactor`).

### QoL, Compatibility & Data Safeguards
- **Hardware Volume-Button Shutter:** Volume Up/Down keys trigger capture strictly on the Camera screen without displaying the system volume HUD.
- **Hold-to-Compare in Darkroom:** Long-press (`300 ms`) on the Darkroom preview peeks cleanly at the cached neutral `PASS1_LINEAR_RAW` original (`ORIGINAL` pill) without interfering with pinch-to-zoom, pan, 50× microscope entry, or Split-Screen Compare.
- **EXIF Recipe Tagging on Export:** Both 8-bit/10-bit Display P3 HEIC and sRGB JPEG exports now automatically write Film Stock, Lens Profile/Stop, and Push/Pull EV into EXIF `ImageDescription` (`0x010E`) and `UserComment` (`0x9286`, `ASCII\0\0\0` header).
- **Vulkan 1.1 / SPIR-V 1.3 Compatibility:** Lowered all 13 compute shaders to `--target-env=vulkan1.1 --target-spv=spv1.3 -O` and Vulkan instance creation to `VK_API_VERSION_1_1` for broader compatibility with older Adreno drivers (e.g., Snapdragon 8 Gen 1 / Galaxy S22 Ultra).
- **Upgrade-Safe Negative Vault (`Room v7 → v8`):** Strictly additive `MIGRATION_7_8` (zero destructive migration on v2+), append-only stock/lens ordinals with defensive unknown-ID & stop clamping, and untouched immutable `.dng` negatives across updates.

## [v0.1.1] — Night Shadow Anchoring, Black Point Control & Stock Calibration

### Darkroom & Vulkan Emulsion / Print Calibration
- **True `D_min + Fog` Shadow Floor Anchoring:** Fixed lifted, green-tinted dark-grey shadow floors in low-light / night shots (most noticeable on **CineStill 800T**) by analytically anchoring Pass 4 (`evalPrintLinearAcescg` in `common_ubo.glsl`) to each stock's DIR-coupled base + spontaneous fog density and replacing the hard `toeFloor` pedestal with a smooth photographic paper toe roll-off across Darkroom, Film Roll previews, HEIC/JPEG exports, and the 33³ live viewfinder LUT.
- **Pass 4 `Black Point` Slider (`Color & Light`):** Added a cached `Black Point` ruler dial (`-0.50` Matte Lift to `+1.00` Deep Toe, default `0.00` True Black) running strictly in Pass 4 (`Pass3CacheKey` hit, instant live scrubbing even with Full-Res MC cached) with Room DB `v6 → v7` recipe persistence.
- **Halation Threshold & `0 EV` Exposure Recalibration (`film_stocks.cpp`):** Raised `halationParams.x` above diffuse white (`1.0` linear ACEScg) on **Portra 400**, **CineStill 800T**, **Tri-X 400**, and **Gold 200** to prevent false diffuse-white halation bloom, and recalibrated `printCurveParams.y` (`printExp`) across all 5 stocks (including **Velvia 50**) so `0 EV` (`18%` gray) anchors cleanly to ~`sRGB 118` instead of rendering `+1.0–1.4 EV` bright.

## [v0.1.0] — Initial Public Release

### Core Emulsion & Vulkan 1.3 Compute Pipeline
- **Dual-Format Linear DNG Ingestion (Pass 1):** Ingests 1-channel Bayer CFA DNGs (`TinyDNG`) and Samsung Galaxy RAW / Expert RAW DNG 1.7 JPEG-XL `LinearRaw` (`libjxl`) with pre-demosaic Big-Endian `OpcodeList2` GainMap correction, highlight recovery, and Linear ACEScg (AP1) VRAM caching.
- **Ray-Traced Patent Lens Optics (Pass 1.5):** Offline CIE 1931 spectral (`400–680 nm`) Snell's-law lens profiles for *Leica Summilux-M 35mm f/1.4 Pre-ASPH*, *Arriflex / Zeiss Distagon 35mm T1.3 Super Speed*, *Nikkor-O Auto 35mm f/2 (1965)*, and *Zeiss Biogon 35mm f/2.8* (plus *Native Off*).
- **Optical Halation (Pass 2):** Resolution-independent dual-radius red-orange backscatter through the film base.
- **Dual Emulsion Engines + Spatial DIR (Passes 3A / 3B / 3C):**
  - **Hybrid Mode:** Near-instant analytical 3-stratum H&D curves calibrated to Monte Carlo parity + resolution-independent Selwyn granularity.
  - **Full-Res Monte Carlo:** 1:1 literal **16.18 billion** silver halide crystal lattice (`4080×3060` 12.48 MP full-frame, crop-scaled) with PCG32 3×3 neighborhood dye clouds, Erlang-4 Poisson photon thresholds, spontaneous fog, 3×3 spatial DIR coupler inhibition / Mackie lines, progressive bath preview, Split-Screen Compare with lockstep zoom/pan, and adaptive `65–85 ms/submit` thermal/TDR chunking (`VkQueryPool`).
- **5 Film Stocks:** **Kodak Portra 400**, **CineStill 800T**, **Kodak Tri-X 400**, **Fujichrome Velvia 50**, and **Kodak Gold 200**.
- **Darkroom Chemistry & Inspection (Pass 4):** Per-layer **Push/Pull** (`-2` to `+3` stops with physical shadow/highlight color crossover), **Bleach Bypass** (silver retention), **Assisted** & **Pure Analog + CMY Enlarger** modes, **3D Grain Microscope** (auto-enters past `50×` zoom), and **Render Telemetry HUD**.
- **Wide-Gamut Exports:** `512×512` tiled **Display P3 HEIC** (`8-bit` Samsung Gallery-zoomable default and `10-bit` archival `Main10`, embedded Display P3 ICC + `nclx` + EXIF) and **8-bit sRGB JPEG** (`libjpeg-turbo`).

### Camera, Flash & Film Roll
- **Direct Camera2 RAW Viewfinder:** Live auto-baked 33³ 3D LUT preview, Sobel focus peaking, tap-to-focus, manual ISO / shutter / focus / EV controls, non-destructive `35mm` (`1.52×`) framing presets, and **Flash support (`Off` / `Auto` / `On`)** backed by a TTL AE precapture state machine with a `1500 ms` Samsung HAL watchdog and manual torch fallback.
- **Virtual Film Roll:** Private `.dng` negative lightbox with synced `NEG` / `POS` preview toggle, accurate physical lens EXIF, external `.dng` import, and direct Hybrid / Full-Res MC Gallery export.

### Verified Devices (`Android 13+` / `minSdk 33` / `Vulkan 1.3`)
- Verified on physical hardware via Samsung Remote Test Lab across **Samsung Galaxy S23, S24, S25, and S26** (Base, Plus, and Ultra — **Qualcomm Adreno 740/750/830/840** and **Exynos AMD Xclipse 940/960**); full GPU telemetry in [`BENCHMARKS.md`](BENCHMARKS.md).

### Known Limitations
- **Telephoto lenses (`3x` / `5x` / `10x`):** Restricted by Samsung's Camera2 HAL for third-party RAW apps; rear capture uses the `1x` main sensor (with a `1.5×` / `35mm` crop option) and supported ultrawide lenses.
- **Galaxy S25 Edge:** `1x` main camera and DNG import work; ultrawide is currently unsupported and automatically hidden.
- **Galaxy FE & non-Samsung Android 13+ phones:** Untested for `v0.1.0` (DNG import works on Vulkan 1.3 devices; live Camera2 RAW behavior may vary by vendor HAL).
- **Deferred to `v0.2.0`+:** Video/Log capture and Early Digital/CCD emulation modes.
