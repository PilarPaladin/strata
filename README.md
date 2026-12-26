<div align="center">

# Strata

**A physically simulated 35mm analog film camera and darkroom powered by Vulkan 1.1+ Compute.**

[![Release v0.2.0](https://img.shields.io/badge/release-v0.2.0-111111?style=for-the-badge)](https://github.com/PilarPaladin/strata/releases/tag/v0.2.0)
[![Android 13+](https://img.shields.io/badge/Android-13%2B%20(SDK%2033)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/PilarPaladin/strata/releases/latest)
[![Vulkan 1.1+](https://img.shields.io/badge/Vulkan-1.1%2B%20Compute-AC162C?style=for-the-badge&logo=vulkan&logoColor=white)](#under-the-hood)
[![License: GPL v3](https://img.shields.io/badge/License-GPL--3.0-blue?style=for-the-badge)](LICENSE)

<br />

[![Download Strata v0.2.0 APK](https://img.shields.io/badge/Download_v0.2.0_APK-GitHub_Releases-E85D04?style=for-the-badge&logo=github&logoColor=white)](https://github.com/PilarPaladin/strata/releases/latest)

*Verified for Samsung Galaxy S23–S26 (Snapdragon & Exynos) on Android 13+.*

<br />

<img src="docs/images/hero-comparison.jpg" alt="Linear RAW sensor capture vs. Strata Monte Carlo film simulation" width="100%" />

<sub><em> Developed in Strata (Full-Res Monte Carlo) &nbsp;·&nbsp; Left: Regular android processing</em></sub>

</div>

---

## What is Strata?

Strata is a real analog film camera and darkroom—not a LUT pack or JPEG filter app. Instead of tinting compressed smartphone photos, it captures linear RAW light straight from your camera sensor and simulates how photons travel through vintage lens glass, bounce off the film base as halation, expose multi-layer silver halide crystals, and develop into C/M/Y dye clouds.

---

## Key Features

- **Manual RAW Camera + Flash:** Direct Camera2 RAW viewfinder built on Strata's consolidated dark design system (`StrataTheme`) with a clean display-referred 33³ 3D LUT preview (`EDGE_MODE_OFF` preview ISP tuning), **live-moving GPU LUT-graded Film Stock thumbnail strip**, hold-to-compare `View original` preview, center horizon leveler, 5 classic aspect ratios (`3:4`, `2:3`, `9:16`, `4:5`, `1:1`), Shutter Timer (`Off` / `2s` / `5s` / `10s`), Sobel focus peaking, tap-to-focus, in-pill tactile EV (dynamically matched to hardware EV steps) / ISO / Shutter / Focus controls, slide-to-expand precision zoom ruler (`14mm`/`23mm`–`50mm`, defaults to native `23mm`), **hardware Volume-Button shutter**, synchronous capture gating, and **Flash support (`Off` / `Auto` / `On`)**.
- **Film Roll, Recycle Bin & Standalone Photo Viewer:** Pinch-to-zoom (`1–6` columns) date-grouped grid, Favorites filter, 30-day recoverable Recycle Bin, and a standalone full-screen photo viewer with atomic 200 MB disk-cached `RAW | POS | NEG` inspection, unified draggable photo + push-up Details & EXIF paging, live-scrubbing centered filmstrip, inline Film Stock / Lens bars, non-interrupting root export progress feedback, and a shared **`Save | Export`** popup dialog (Save edits inside Strata or Export **Quick Develop** Hybrid JPEG, **Studio Develop** Monte Carlo JPEG, or **Original 16-bit DNG**).
- **Borderless Darkroom Editor:** Pure-black borderless control deck with 5-tab icon-only navigation (**Crop & Straighten**, **Stocks & Optics**, **Color & Light**, **Physics**, **3D Microscope**), fixed-center scrolling tick-mark rulers, interactive **persisted** draggable 4-corner/4-edge/inside-box **Crop**, Rotate 90°, Flip & Straighten with focal zoom (`23–50mm`) & smooth auto-center refit on exit, centered top-bar `RAW | POS | NEG` switcher, Split-Screen Compare, **long-press anywhere Hold-to-Compare RAW**, one-tap **Revert** (keeping shot film stock & lens), **Full-Frame "Darkroom Tray Emergence"** development animation for Monte Carlo renders, and a compact native-font **Detailed Telemetry HUD**.
- **Two Emulsion Engines + Persistent MC Cache:** Switch seamlessly between **Hybrid Mode** (near-instant analytical engine for daily shooting and smooth darkroom scrubbing) and **Full-Res Monte Carlo** (simulates **16.18 billion** physical silver halide crystals on a 12.5 MP frame with smooth organic tray emergence and 400ms grain crystallization). Completed full-resolution Monte Carlo renders persist atomically in a bounded **500 MB** private cache (`filesDir/mc_cache/`), surviving app restarts with instant repeat **Studio Develop** exports.
- **6 Film Stocks:** **Kodak Portra 400** (C-41, 5500K), **CineStill 800T** (Tungsten 3200K, high halation), **Kodak Tri-X 400** (Panchromatic B&W), **Fujichrome Velvia 50** (E-6 slide), **Kodak Gold 200** (C-41, 5500K), and **Fujifilm Superia X-TRA 400** (90s consumer C-41, punchy contrast & green-cyan shadow character).
- **Vintage Optics, Quartz Date Back, Lab Chemistry & 3D Grain Microscope:**
  - **5 Ray-Traced Patent & Disposable Lens Profiles:** *Leica Summilux-M 35mm f/1.4 Pre-ASPH*, *Zeiss Distagon 35mm T1.3 Super Speed*, *Nikkor-O Auto 35mm f/2 (1965)*, *Zeiss Biogon 35mm f/2.8*, and *30mm f/10 Plastic Disposable* (plus *Native Off*).
  - **Physical Quartz Date Stamp (Body-Level — All Stocks):** Optically lenslet-blurred 7-segment LED date back injected pre-halation and pre-emulsion so digits naturally halate, pick up real film grain, and glow white/silver on Tri-X (`Off` or `On` using the real DNG EXIF capture date in `'YY MM DD`, `MM DD 'YY`, or `DD MM 'YY`).
  - **Darkroom Chemistry:** Per-layer **Push/Pull** (`-2` to `+3` stops with realistic shadow/highlight color crossover), **Bleach Bypass** (silver retention), **Print Black Point** (`D_min + fog` true-black shadow anchoring & toe shaping), **Assisted** & **Pure Analog + CMY Enlarger** modes, and richer optical **Vignette**.
  - **3D Grain Microscope & Validated DNG Import:** Pinch past `60×` in Darkroom (or tap the Microscope tab) for an unobstructed, demand-rendered 3D emulsion crystal/dye-cloud inspector with collapsible micron depth legend, `Photo | 3D Grain` switcher, fixed-center Magnification ruler, `3D | Top | Side | Spin` showcase turntable angle presets, and a physically calibrated optical `µm` scale bar — or import external Bayer CFA and DNG 1.7 JPEG-XL `LinearRaw` `.dng` files with pre-insert validation.
- **Wide-Gamut Exports + EXIF Recipe Tagging:** Export as **Display P3 JPEG**, **Display P3 HEIC** (10-bit archival `Main10` or 8-bit Gallery-zoomable `Main`, hardware-encoded with embedded Display P3 ICC), **8-bit sRGB JPEG** (`libjpeg-turbo`), or **Original 16-bit DNG**, automatically writing Film Stock, Lens Profile/Stop, and Push/Pull EV into EXIF `ImageDescription` & `UserComment`.

<table>
  <tr>
    <td align="center" width="33.3%">
      <img src="docs/images/ui-camera.png" alt="Strata Camera Viewfinder UI" width="100%" /><br />
      <sub><strong>Manual RAW Camera</strong></sub>
    </td>
    <td align="center" width="33.3%">
      <img src="docs/images/ui-darkroom.png" alt="Strata Darkroom Editor UI" width="100%" /><br />
      <sub><strong>Analog Darkroom</strong></sub>
    </td>
    <td align="center" width="33.3%">
      <img src="docs/images/ui-microscope.png" alt="Strata 3D Grain Microscope" width="100%" /><br />
      <sub><strong>3D Grain Microscope</strong></sub>
    </td>
  </tr>
</table>

---

## Device Compatibility & Known Limitations

- **Requirements:** Android 13+ (`minSdk 33`, `arm64-v8a`) with **Vulkan 1.1+ (`SPIR-V 1.3`)** and **Camera2 RAW** (`REQUEST_AVAILABLE_CAPABILITIES_RAW`) support.
- **Verified (`v0.2.0`):** **Samsung Galaxy S23, S24, S25, and S26 series** (Base, Plus, and Ultra — **Snapdragon & Exynos**), tested on physical hardware via Samsung Remote Test Lab and S23+ hardware runs. Vulkan 1.1 / SPIR-V 1.3 lowering also expands driver compatibility to older Adreno GPUs (e.g., Snapdragon 8 Gen 1 / Galaxy S22 Ultra).
- **Known Limitations:**
  - **Telephoto lenses (`3x` / `5x` / `10x`):** Restricted by Samsung's Camera2 HAL for third-party RAW apps. Strata captures from the `1x` main sensor (defaulting to native `23mm` with dynamic persistent `23/28/35/50mm` framing, plus ultrawide where supported).
  - **Galaxy S25 Edge:** `1x` main camera and DNG import work; the ultrawide lens is currently unsupported and automatically hidden.
  - **Galaxy S22, Galaxy FE & non-Samsung Android 13+ phones:** Community-testable on `v0.2.0`. Importing `.dng` files into the Darkroom works on Vulkan 1.1+ devices, while live Camera2 RAW capture may vary by vendor HAL.

---

## Render Speed at a Glance

Typical **Full-Res 12.5 MP (`4080×3060`) Monte Carlo** wall-clock render times (`16.18B` crystals, cold pass) measured on physical devices. **Hybrid Mode** is near-instant across all supported phones.

| Device Generation | GPU | Full-Res MC (12.5 MP) |
| :--- | :--- | :---: |
| **Galaxy S23+** | Adreno 740 | `71.9 s` |
| **Galaxy S24+ (Exynos)** | Xclipse 940 | `52.0 s` |
| **Galaxy S24 Ultra (Snapdragon)** | Adreno 750 | `42.7 s` |
| **Galaxy S25 / S25 Ultra** | Adreno 830 | `30.5 – 32.0 s` |
| **Galaxy S26 (Exynos) / S26 Ultra\*** | Xclipse 960 / Adreno 840 | `39.2 s` / `31.8 s` |

<sub><em>*S26 Ultra RTL test unit started in a thermally warm state (<code>Moderate 92%</code>).</em></sub>

Want the full per-pass `VkQuery` GPU telemetry, thermal data, and cropped runs? See [`BENCHMARKS.md`](BENCHMARKS.md).

---

## Quick Install

1. Open the [**Strata `v0.2.0` Release**](https://github.com/PilarPaladin/strata/releases/latest) page on your phone and download the `.apk` file.
2. Tap the downloaded APK in your browser or **My Files** app. If prompted, enable **Install unknown apps** for that app in Android Settings.
3. Launch **Strata**, grant Camera permission, and start shooting (or tap the Film Roll to import an existing `.dng` negative).

---

## Under the Hood

<details>
<summary><strong>Vulkan 1.1+ Compute Pipeline &amp; Camera2 Architecture</strong></summary>

<br />

All compute passes execute in scene-referred **Linear ACEScg (AP1)** using `RGBA16F` intermediate storage images with `FP32` internal math, PRNG state, and accumulators (`RGBA32F` Monte Carlo Nutting accumulator). All 13 shaders compile to **SPIR-V 1.3 / Vulkan 1.1** (`glslc --target-env=vulkan1.1 --target-spv=spv1.3 -O`) with `VK_API_VERSION_1_1` for driver-safe execution across older and current Qualcomm Adreno and AMD Xclipse GPUs.

1. **Pass 1 — Linear DNG Ingestion & Calibration (`demosaic.comp`):**
   - Dual-format reader supporting **1-channel Bayer CFA DNGs** (`TinyDNG`) and **Samsung Galaxy RAW / Expert RAW DNG 1.7 JPEG-XL `LinearRaw`** (`libjxl`), with a custom Big-Endian `OpcodeList2` GainMap parser applied strictly pre-demosaic.
   - Performs black/white normalization, GainMap shading correction, Bayer demosaicing (CFA only), highlight recovery, and dual-illuminant `ColorMatrix` / `CameraCalibration` / `ForwardMatrix` + `BaselineExposure` conversion into Linear ACEScg, cached in VRAM for instant Darkroom scrubbing.
2. **Pass 1.5 — Ray-Traced Patent & Disposable Lens Optics (`lens_core.comp`, `lens_glare_mip.comp`, `lens_ghosts.comp`):**
   - Evaluates offline CIE 1931 spectral (`400–680 nm`) 3D Snell's-law ray-traced tables (including the fixed `f/10` 30mm uncoated plastic meniscus profile) using strictly non-negative convex AP1 chief-ray + PSF evaluation for distortion, lateral chromatic aberration, stop-interpolated vignetting, field-varying coma, multi-scale veiling glare, and optical surface ghosts.
2.5. **Physical Quartz Date Stamp (`date_stamp.comp`):**
   - Resolution-independent optical lenslet-blurred 7-segment red-orange LED stamp injected into Linear ACEScg **before Pass 2 and Pass 3** at a minilab-safe `~4.5–5%` upright bottom-right inset across all 4 rotations, so digits naturally halate, pick up real emulsion grain, and turn white/silver on Tri-X 400.
3. **Pass 2 — Optical Halation (`halation.comp`):**
   - Resolution-independent dual-radius separable backscatter triggered above diffuse-white highlight thresholds, simulating bright specular highlights reflecting off the film base back through the red-sensitive bottom layer.
4. **Pass 3A (Hybrid) vs. Pass 3B (Monte Carlo) + Pass 3C (Spatial DIR):**
   - **Pass 3A (`emulsion_hybrid.comp`):** 3-stratum Nutting/Beer-Lambert analytical H&D curves calibrated directly against Pass 3B's mean response, paired with resolution-independent Selwyn granularity.
   - **Pass 3B (`emulsion_montecarlo.comp`):** Stateless PCG32 3×3 neighborhood dye-cloud simulation anchored in physical 35mm microns (`24,000 µm` short edge, `16.18B` full-frame crystal lattice on 12.5 MP Portra 400). Models 3 speed strata with Beer-Lambert depth attenuation, log-normal crystal radii (`r²` tabular T-grain vs. `r³` cubic Tri-X), exact Erlang-4 / Gamma(4,1) Poisson photon arrival thresholds, spontaneous chemical fog, and per-layer Push/Pull depth kinetics.
   - **Adaptive Thermal / TDR Chunking (`tile_scheduler.h`):** Dynamically targets `65–85 ms` per `vkQueueSubmit` using live `VkQueryPool` GPU timestamps (`409–1,222` submits across Adreno 740/750/830/840 and Xclipse 940/960) to prevent Android GPU watchdog timeouts (`VK_ERROR_DEVICE_LOST`) while running progressive full-frame bath passes or `128×128` tiled export.
   - **Pass 3C (`dir_diffusion.comp`):** Spatial 3×3 inter-layer DIR coupler inhibition and intra-layer Mackie-line edge acutance shared identically by Pass 3A and Pass 3B.
5. **Pass 4 — Print / Negative Output & Encoding (`output_transform.comp`):**
   - Applies Bleach Bypass silver retention, Assisted or Pure Analog CMY enlarger filtration, `0 EV` (`18%` gray) calibrated & `D_min + fog` true-black anchored RA-4 / E-6 / silver-gelatin tone curves with adjustable Print Black Point toe shaping, AgX-style highlight inset, soft gamut mapping to Display P3 / sRGB, Pipeline X-Ray visualization, and `P010` / `RGBA8` output (`HeicP3Exporter` `512×512` tiled HEIF `grid` + `JpegSrgbExporter`).

**Camera2 RAW + Flash State Machine (`FlashStateMachine.kt` & `Camera2RawController.kt`):**
- Uses a deterministic single-threaded state machine for `Off` / `Auto` / `On` flash: runs `CONTROL_AE_PRECAPTURE_TRIGGER_START` TTL metering with temporary `CONTROL_AE_LOCK` bypass, skips pre-flash on `Auto` when AE is already `CONVERGED`, and automatically falls back from `FLASH_MODE_SINGLE` to a `150 ms` `FLASH_MODE_TORCH` warmup under manual exposure if the HAL rejects single-flash bursts.
- Enforces a **`1500 ms` HAL precapture watchdog**, a **`6 s` still-capture watchdog** with synchronous shutter gating, and a **`2000 ms` first-frame watchdog** plus Android 15+ `CameraDeviceSetup` probing with multi-vendor fallback tiers so lenses and shutters never stall.

</details>

<details>
<summary><strong>Repository Architecture</strong></summary>

<br />

```text
strata/
├── film-core/               # Platform-agnostic C++20 + Vulkan 1.1+ Compute core (zero Android/JNI deps)
│   ├── dng/                 # Dual DNG loader (TinyDNG Bayer CFA + libjxl LinearRaw + OpcodeList2 GainMap)
│   ├── include/agx/         # Public C++ pipeline, DNG, and film stock headers
│   ├── optics/              # Generated CIE 1931 Snell's-law patent & disposable lens profile tables
│   ├── pipeline/            # Vulkan loader, GPU/tile schedulers, Pass 1–4 + Date Stamp + Microscope + 3D LUT orchestration
│   ├── shaders/             # 13 GLSL 450 compute shaders (.comp) + shared std140 UBO/physics (common_ubo.glsl)
│   ├── stocks/              # Physical emulsion UBO presets for all 6 film stocks
│   └── tests/               # Native DNG ingestion unit tests
├── tools/
│   ├── film-cli/            # Desktop Vulkan CLI harness for DNG inspection, X-Ray dumps, & H&D calibration
│   └── lens-raytrace/       # Offline Python spectral raytracer generating film-core/optics/lens_profiles.cpp
├── android/
│   └── app/
│       ├── build.gradle.kts # minSdk 33, targetSdk/compileSdk 36, NDK 29, CMake 3.31.6, Compose BOM
│       └── src/main/
│           ├── cpp/jni/     # Thin JNI bridge binding film-core to Android
│           └── java/com/agxdarkroom/
│               ├── camera/       # Direct Camera2 RAW controller, FlashStateMachine, RawLensDiscovery, GLES3 viewfinder
│               ├── crash/        # Local-only StrataCrashReporter & isolated :crash_recovery CrashActivity
│               ├── data/         # Room v10 Negative Vault, persistent 500 MB FullResMcCache, atomic 200 MB preview cache, StorageGuard, PendingMediaStoreTracker, WorkManager workers
│               ├── export/       # Display P3 JPEG/HEIC (HeicP3Exporter) & sRGB JPEG (JpegSrgbExporter)
│               ├── nativebridge/ # Kotlin JNI wrappers & render telemetry models
│               └── ui/           # Consolidated StrataTheme design system, Camera, Film Roll, Photo Viewer, Darkroom, & 3D Grain Microscope
├── refs/                    # Technical specification, v3 blueprint, and Camera2 API probe notes
├── BENCHMARKS.md            # Full S23–S26 VkQuery GPU benchmarks, thermal telemetry, & per-pass breakdowns
└── LICENSE                  # GNU General Public License v3.0
```

</details>

<details>
<summary><strong>Building from Source &amp; Contributing</strong></summary>

<br />

### Prerequisites
- **Android Studio** (or Android SDK Command-Line Tools) with **JDK 17**
- **Android SDK Platform 36** (`compileSdk 36`, `minSdk 33`)
- **Android NDK `29.0.14206865`** (includes `glslc` shader compiler in `shader-tools/`)
- **CMake `3.31.6`** & **Ninja** (installed via Android Studio SDK Manager)
- *(Optional, desktop CLI only)* **Vulkan SDK** for building `tools/film-cli/` on Windows/Linux

### Build & Test Commands

```bash
# Clone the repository
git clone https://github.com/PilarPaladin/strata.git
cd strata/android

# Build arm64-v8a debug APK (compiles all 13 Vulkan shaders -> SPIR-V 1.3, film-core C++20, and Kotlin app)
./gradlew assembleDebug

# Run JVM unit tests (Camera2 FlashStateMachine, lens discovery, focal length math, metadata resolver, etc.)
./gradlew testDebugUnitTest

# Build release APK
./gradlew assembleRelease
```

On Windows PowerShell, replace `./gradlew` with `.\gradlew.bat`.

### Help Test Untested Devices!
Running Strata on a **Galaxy FE**, **Pixel**, **OnePlus**, **Xiaomi**, **Sony**, or another Android 13+ Vulkan 1.3 phone? We'd love your hardware data!

Please [open a GitHub Issue](https://github.com/PilarPaladin/strata/issues/new) with:
1. Your **device model**, **SoC / GPU**, and **Android version**.
2. Whether **Camera2 RAW capture** (main / ultrawide / flash) and **DNG import** work.
3. A screenshot of Strata's **Render Telemetry** sheet after a **Full-Res Monte Carlo** render.

</details>

---

## License & Privacy

Strata is free and open-source software licensed under the **GNU General Public License v3.0** — see [`LICENSE`](LICENSE), [`PRIVACY.md`](PRIVACY.md) ([Privacy Policy](PRIVACY.md)), and [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
