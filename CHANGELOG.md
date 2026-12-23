# Changelog

All notable changes to **Strata** will be documented in this file.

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
