# Strata (`strata`) — Engineering Rules & Architecture Invariants

**App Name:** Strata (`v0.1.2`)  
**Repository:** `strata` (`https://github.com/PilarPaladin/strata`, Public, **GPL-3.0**)  
**Target & Compatibility:** Android 13+ (`minSdk = 33`, `compileSdk/targetSdk = 36`, `arm64-v8a`), **Vulkan 1.1+ Compute (`SPIR-V 1.3`)**, and **Camera2 `RAW_SENSOR`**. Verified on real hardware (Samsung Remote Test Lab + S23+ physical testing) across **Samsung Galaxy S23, S24, S25, and S26** (Base, Plus, Ultra — **Adreno 740/750/830/840** and **Exynos AMD Xclipse 940/960**), with Vulkan 1.1 / SPIR-V 1.3 lowering expanding driver compatibility to older Adreno GPUs (e.g., Snapdragon 8 Gen 1 / S22 Ultra).  
**Source of Truth:** [BENCHMARKS.md](BENCHMARKS.md), [refs/project_proposal_technical_specification.md](refs/project_proposal_technical_specification.md), [refs/overhaul_v3_blueprint.md](refs/overhaul_v3_blueprint.md), and [refs/api-probe.md](refs/api-probe.md)

---

## 1. Non-Negotiable Architecture Invariants

1. **Decoupled Core (`film-core/`):**
   - `film-core/` (C++20, Vulkan 1.1+ Compute, GLSL `.comp` → SPIR-V 1.3) MUST have **zero Android/JNI/Java dependencies**.
   - It builds both as an Android NDK static library (via `android/app/src/main/cpp/jni/`, keeping `namespace = "com.agxdarkroom"` untouched to preserve all `Java_com_agxdarkroom_*` JNI symbols while `applicationId = "com.pilarpaladin.strata"`) and as a desktop/CLI Vulkan harness (`tools/film-cli/`).
2. **Pass 1 — Dual-Format DNG Ingestion & Calibration (`film-core/dng/`, `demosaic.comp`):**
   - Must support **both**:
     1. **1-Channel Bayer CFA DNGs** (`PhotometricInterpretation = 32803`, `SamplesPerPixel = 1`, Uncompressed / Lossless JPEG) via `TinyDNG` + custom Big-Endian `OpcodeList2` (`0xC741`, GainMap opcode ID `9`) parser.
     2. **Samsung Galaxy RAW / Expert RAW DNG 1.7** (`PhotometricInterpretation = 34892` `LinearRaw`, `SamplesPerPixel = 3`, `16-bit`, `Compression = 52546` JPEG-XL) via **`libjxl`** + the same metadata/`OpcodeList2` parser.
   - Never assume `OpcodeList2` goes after demosaicing. Per DNG spec, GainMaps are ALWAYS applied **pre-demosaic** (right after Black/White normalization).
   - Order: `Black/White normalize → OpcodeList2 GainMap → (CFA only: temp WB gains → Malvar-He-Cutler / Hamilton-Adams Bayer demosaic → undo temp WB) → Highlight recovery → Camera Native to Linear ACEScg (AP1)` using dual-illuminant `ColorMatrix1/2`, `CameraCalibration1/2`, `ForwardMatrix1/2`, and DNG tag `50730` (`BaselineExposure`), cached full-res in VRAM (`RGBA16F`).
   - Support two toggleable Darkroom WB modes:
     - **Assisted / Stock-Native (Default):** Applies `AsShotNeutral` relative to stock native balance (`5500K` daylight vs. `3200K` CineStill 800T) + Temp/Tint override sliders.
     - **Pure Analog + CMY Enlarger (Toggle):** Bypasses `AsShotNeutral` into the emulsion and exposes subtractive CMY enlarger filtration in Pass 4 before the print curve.
3. **Pass 1.5 — Ray-Traced Patent Lens Optics (`film-core/optics/`, `lens_core.comp`, `lens_glare_mip.comp`, `lens_ghosts.comp`):**
   - Evaluates offline CIE 1931 spectral (`400–680 nm`) 3D Snell's-law ray-traced lens tables (`tools/lens-raytrace/` → `lens_profiles.cpp`): *Native (Off)*, *Leica Summilux-M 35mm f/1.4 Pre-ASPH*, *Arriflex / Zeiss Distagon 35mm T1.3 Super Speed*, *Nikkor-O Auto 35mm f/2 (1965)*, *Zeiss Biogon 35mm f/2.8*, and *30mm f/10 Plastic Disposable* (`LensProfileId::Disposable30 = 5`, fixed `f/10`, heavy natural vignetting, soft corners, mild PMMA lateral CA, auto-paired with `Superia X-TRA 400`).
   - Models distortion, lateral chromatic aberration, stop-interpolated vignetting, field-varying coma/astigmatism, multi-scale veiling glare, and optical surface ghosts in Linear ACEScg using strictly non-negative convex AP1 chief-ray + PSF evaluation (`evalConvexComaPsf`, preventing `PROXY_2MP` dark-noise noise rectification / center red-ring halos).
3.5. **Physical Quartz Date Stamp (`date_stamp.comp`, Pre-Pass 2):**
   - Body-level feature (default `Off`) available across **all** film stocks (`Off` / `Capture Date` from DNG `DateTimeOriginal` EXIF / `Retro Year` with real month/day + custom year `1970..2099`; formats `'YY MM DD`, `MM DD 'YY`, `DD MM 'YY`).
   - Injects resolution-independent, height-proportional optical lenslet-blurred 7-segment red-orange LED digits (`~1.0, 0.22, 0.04` at ~`2.35` linear ACEScg) into the working linear buffer **before Pass 2 (Halation) and Pass 3 (Emulsion)** at a minilab-safe ~`4.5–5%` upright bottom-right inset across all 4 rotations (`0/90/180/270°`), so digits naturally halate, pick up real silver halide grain, and develop as glowing white/silver on `Tri-X 400` without ever mutating cached Pass 1 VRAM or the underlying `.dng`.
4. **Working Color Space & Buffer Precision:**
   - All compute passes run in **Linear ACEScg (AP1)** to avoid negative-channel clipping before `log10(E)` and Poisson photon sampling.
   - Intermediate pass storage images use **`RGBA16F`** (`VK_FORMAT_R16G16B16A16_SFLOAT`); Monte Carlo Nutting accumulator uses **`RGBA32F`**; internal shader math, PRNG, and accumulators MUST stay in **`FP32`**.
   - Soft gamut-map from ACEScg to Display P3 / sRGB only in Pass 4 (`output_transform.comp`).
5. **Pass 2 (Halation) & Pass 3A / 3B / 3C (Emulsion + Spatial DIR) & Cross-GPU TDR Safety:**
   - **Pass 2 (`halation.comp`):** Resolution-independent dual-radius red-orange optical halation backscatter.
   - **Design Philosophy:** Pass 3A (Hybrid) is for fast daily shooting; **Pass 3B (Monte Carlo) is the no-compromises, physics-honest reference simulator** — prioritize maximum physical fidelity over render time. Never blend Pass 3B with Pass 3A (`evalHybrid*`) or artificially couple R/G/B into shared `dLuma` at `Grain = 1.0`.
   - **Pass 3B (`emulsion_montecarlo.comp`):** 1:1 Direct Monte Carlo 3-stratum overlapping dye-cloud simulation anchored in physical 35mm microns (`24,000 µm` short edge; **`16.18B` silver halide crystal lattice** on a full `4080×3060` 12.48 MP frame, dynamically scaled across sensor resolutions & active crops): stateless PCG32 PRNG, 3 speed strata (Fast/Med/Slow) with Beer-Lambert depth attenuation, log-normal crystal radii (`r²` T-grain vs. `r³` cubic Tri-X), exact **Erlang-4 / Gamma(4,1)** Poisson photon arrival threshold + spontaneous fog (`p_fog`), Nutting/Beer-Lambert additive optical density + coupler exhaustion, and per-layer Push/Pull developer kinetics (depth-coupled cool-to-warm color crossover, exact identity at `0.0` and neutral on B&W).
   - **Pass 3C (`dir_diffusion.comp`):** Shared 3×3 spatial inter-layer DIR coupler inhibition + intra-layer Mackie-line edge acutance applied identically to Pass 3A and Pass 3B.
   - **MANDATORY TDR & Driver Guardrails (Adreno 730/740–840 & Xclipse 940–960):**
     - Never dispatch a full 12.5 MP Monte Carlo frame in one `vkQueueSubmit`. Use adaptive thermal/TDR chunking (`TileScheduler`, targeting **`65–85 ms` per submit** via live `VkQueryPool` GPU timestamps; `409–1,222` submits across S23–S26, zero `VK_ERROR_DEVICE_LOST`) with fence wait, cancellation check, ROI support, and progressive full-frame bath passes in Darkroom UI.
     - Always compile all 13 shaders with **`glslc --target-env=vulkan1.1 --target-spv=spv1.3 -O`** and request **`VK_API_VERSION_1_1`** in `vk_context.cpp` (zero Vulkan 1.2/1.3-exclusive APIs or extensions) so Adreno GPUs never hit SPIR-V 1.6 `LocalSizeId` miscompilation and older Vulkan 1.1/1.2 drivers (e.g., Snapdragon 8 Gen 1 / S22 Ultra) stay supported.
   - **Hybrid, Microscope & Exposure Calibration Parity:** Keep Pass 3A (`evalHybridRawFraction`), Pass 3B (`emulsion_montecarlo.comp`), and the 3D Grain Microscope (`microscope_sample.comp` + `pass_microscope_lut.cpp`) mathematically aligned across all 6 stocks (`Portra 400`, `CineStill 800T`, `Tri-X 400`, `Velvia 50`, `Gold 200`, `Superia X-TRA 400`; calibrated RMSE `0.0072–0.0125`). Every stock MUST anchor `0 EV` (`0.18` linear ACEScg) to `sRGB ~118`, keep `D_min + fog` anchored to true black `0.0`, and keep `halationParams.x > 1.0f` linear so diffuse whites never halate.
6. **Darkroom Interactivity, 3D Grain Microscope & One UI UX:**
   - Live slider scrubbing runs Passes 1.5–4 on a **~2 MP screen-sized proxy** using resolution-independent optics/halation/grain units. Pinch-to-1:1 zoom computes a crisp full-res viewport ROI tile; zooming past **`50×`** automatically transitions into the interactive **3D Grain Microscope** GLES3 crystal-slab viewer; Export runs full-res (within active crop).
   - **Samsung One UI Native Identity:** Launch straight into Camera (no bottom nav bar; circular **Film Roll** thumbnail beside shutter syncing `NEG`/`POS` preference; `OrientationEventListener` auto-rotating icons + EXIF; hardware Volume-Button shutter strictly on Camera), **Film Roll** lightbox contact sheet (`PASS3_EMULSION_DENSITY` inverted negative + `NEG`/`POS` toggle + direct Quick Hybrid / Full-Res MC Gallery Save), and Samsung Photo Editor-style Darkroom with Split-Screen Compare zoom/pan and long-press **Hold-to-Compare** (`PASS1_LINEAR_RAW` neutral peek). Leave the app launcher icon untouched for the user's custom design.
7. **Pass 4 — Print/Negative Output & Dual-Format Export (`output_transform.comp`, `HeicP3Exporter.kt`, `JpegSrgbExporter.kt`):**
   - Applies Bleach Bypass (retained metallic silver), Assisted / Pure Analog CMY enlarger filtration, `D_min + fog` true-black anchored filmic paper/slide tone curves + cached `Black Point` slider (`[-0.50..+1.00]`), AgX-style highlight inset, soft ACEScg → Display P3 / sRGB gamut mapping, and Pipeline X-Ray visualization.
   - **Display P3 HEIC (512×512 Tiled HEIF `grid`, No `MediaFormat` P3 Pitfall):** Vulkan `P010` → Android HW `MediaCodec` (`512×512` intra tiles) → custom ISOBMFF `grid` muxer (`ispe` `essential = false`, `dimg`, hidden `hvc1` tiles, explicit Display P3 ICC `colr` `prof` + `colr` `nclx` `primaries=12, transfer=13, matrix=6, full_range=1` + `irot` + `Exif`). Exposes both **`8b` (default, Bayer-dithered `HEVCProfileMain`, full 1:1 Samsung Gallery pinch-to-zoom in Display P3)** and **`10b` (Archival `HEVCProfileMain10` `P010` Display P3)**.
   - **8-bit sRGB JPEG & EXIF Recipe Tagging:** `libjpeg-turbo` with embedded sRGB ICC profile + EXIF. Both HEIC and JPEG exports automatically write Film Stock, Lens Profile/Stop, and Push/Pull EV into EXIF `ImageDescription` (`0x010E`) and `UserComment` (`0x9286`, `ASCII\0\0\0` header) via `exif_builder.cpp` + `ExportExifFormatter.kt`.
8. **Direct Camera2 RAW, Flash Precapture State Machine & Live Viewfinder:**
   - Use **Direct Camera2 API** (not CameraX) for deterministic physical lens IDs, `STATISTICS_LENS_SHADING_MAP_MODE_ON`, paired `RAW_SENSOR` + `TotalCaptureResult` → `DngCreator`, tap-to-focus (`CONTROL_AF_MODE_AUTO` hold + reset), hardware Volume-Button shutter, and full manual 3A.
   - **Preview Stream Cleanliness:** Repeating preview requests explicitly set `EDGE_MODE = EDGE_MODE_OFF` and `NOISE_REDUCTION_MODE = NOISE_REDUCTION_MODE_FAST` (leaving `TEMPLATE_STILL_CAPTURE` untouched) and cap 4:3 preview buffers at `1920` (`1440` fallback) with `GL_LINEAR` filtering to prevent ISP sharpening halos and `>2×` non-mipmapped OES aliasing.
   - **Flash Precapture State Machine (`FlashStateMachine.kt`):** Supports `Off` / `Auto` / `On` with TTL `CONTROL_AE_PRECAPTURE_TRIGGER_START`, temporary `CONTROL_AE_LOCK` bypass, `Auto` fast-path when `CONVERGED`, manual `FLASH_MODE_SINGLE` → `150 ms` `FLASH_MODE_TORCH` fallback, and a **`1500 ms` Samsung HAL precapture watchdog**.
   - **Lens Probing & Watchdog (`RawLensDiscovery.kt`, `Camera2RawController.kt`):** Android 15+ `CameraDeviceSetup.isSessionConfigurationSupported` zero-open probing + API 29+ session check + **`2000 ms` first-frame watchdog** with persisted auto-hide for HAL-stalled secondary lenses (e.g., Galaxy S25 Edge ultrawide).
   - **Live Viewfinder Shader:** Auto-bakes a display-referred **33³ 3D LUT** directly from Vulkan (`bake_lut3d.comp`, separating stock chromaticity from display-referred luminance so shadows stay open with `dOut/dIn ~1.0×` instead of double tone-mapping Samsung's ISP S-curve) and runs it + **Sobel focus peaking** + subtle optical lens vignette in a native GLES3 viewfinder renderer.
   - **Capture Workflow (Virtual Film Roll Only):** Shutter always saves full linear `.dng` privately to **Film Roll** (`context.filesDir/negatives/`) + generates true inverted negative thumbnail + cached positive preview. Rear `1x` framing defaults to **`23mm` (`1.0×` native)** on first launch and dynamically persists/restores the user's last-selected focal length (`23/28/35/50mm` or pinch zoom) in `VaultPreferences.activeCropFactor`.
9. **Forward & Backward Compatibility Safeguards (Mandatory Across Every Future Release):**
   - **Non-Destructive Room Migrations (`DarkroomDatabase.kt`):** Every schema update (currently `v8`, contiguous `v2 → v8`) MUST use strictly additive `ALTER TABLE ... ADD COLUMN ... NOT NULL DEFAULT ...` migrations and MUST NEVER enable `fallbackToDestructiveMigration()` on v2+ databases. All negatives captured on `v0.1.0`, `v0.1.1`, `v0.1.2`, and future versions must survive upgrades intact with automated migration unit tests.
   - **Append-Only Enum Ordinals & Defensive Clamping:** Never renumber or repurpose existing `StockId` (`0..5`) or `LensProfileId` (`0..5`) ordinals. Always defensively clamp/fallback unknown or out-of-range IDs (`stockId`, `lensProfileId`, `dateStampMode`, `dateStampFormat`, `opticalStopF`, `activeCropFactor`) in C++, JNI, Kotlin `NegativeRecipe.clamped()`, and `VaultPreferences` instead of throwing exceptions.
   - **Immutable Raw `.dng` Negatives:** Never mutate captured or imported `.dng` files in `filesDir/negatives/` in place. All darkroom edits, Push/Pull, lens profiles, Black Point, and Quartz Date Stamps remain strictly non-destructive recipe metadata so every raw negative stays permanently readable across all future Strata updates and desktop RAW editors.

---

## 2. Intentional Scope / Constraints for `v0.1.x` (Do Not "Fix" Without Asking)

- **Rear Main Sensor Policy:** Rear capture is intentionally locked to the `1x` main sensor (plus verified ultrawide where supported); Samsung's Camera2 HAL restricts third-party telephoto (`3x`/`5x`/`10x`) RAW capture. Do not add telephoto workarounds or non-RAW JPEG fallback lenses.
- **Galaxy S25 Edge Ultrawide:** Unsupported on `v0.1.x` and intentionally hidden via session probing / watchdog (`1x` main camera and DNG import work).
- **Untested Devices:** Galaxy FE and non-Samsung Android 13+ devices are untested for `v0.1.x` (DNG import works on Vulkan 1.1+ devices; live Camera2 RAW varies by vendor HAL).
- **Deferred Roadmap Features:** Video/Log capture and Early Digital/CCD emulation modes are explicitly deferred to `v0.2.0`+.

---

## 3. Local Environment & Repo Conventions

- **OS / Shell:** Windows PowerShell 5.1 (avoid bash `&&` / `||` chaining; use `;` and check `$LASTEXITCODE`).
- **Installed Toolchains:**
  - Android SDK: `%LOCALAPPDATA%\Android\Sdk` (`android-36`, `build-tools 35.0.0/36.0.0`, `ndk/29.0.14206865`, `cmake/3.31.6`, `platform-tools/adb.exe`)
  - Shader Compiler (`glslc`): `%LOCALAPPDATA%\Android\Sdk\ndk\29.0.14206865\shader-tools\windows-x86_64\glslc.exe` (or `%VULKAN_SDK%\Bin\glslc.exe`)
  - Build tools: `cmake`, `ninja`, `gh`, `git`, `android` CLI
- **Git / Binary Hygiene:**
  - Keep `refs/dng-samples/*.dng`, release signing keys (`*.jks`, `*.keystore`, `keystore.properties`, `local.properties`), build directories (`build/`, `android/.gradle/`, `android/app/build/`, `.cxx/`), and CLI dumps out of Git via `.gitignore`.
  - Keep `.agents/`, `.github/`, `docs/images/`, `GEMINI.md`, `BENCHMARKS.md`, `CHANGELOG.md`, `LICENSE` (GPL-3.0), and `refs/*.md` tracked in Git.
- **Project Skills:** Check `.agents/skills/` before working on DNG parsing (`dng-inspection`), Vulkan shaders/pipeline (`vulkan-emulsion-pipeline`), or Android Camera2/Flash/HEIC (`android-camera2-heic`).
