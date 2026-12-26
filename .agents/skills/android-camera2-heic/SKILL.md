---
name: android-camera2-heic
description: >-
  Implement Android 13+ (minSdk 33, targetSdk 36) hardware MediaCodec P010 ->
  tiled Display P3 HEIC export, libjpeg-turbo sRGB export, Direct Camera2 strict
  RAW-only capture + Flash precapture state machine, auto-baked 33x33x33 LUT
  viewfinder shader, and foreground GPU priority arbitration across Galaxy S23-S26.
---

# Android 13+ (`minSdk 33`) Camera2, Flash, Viewfinder & Display P3 HEIC Runbook (`v0.2.0`)

Use this skill when working inside `android/` (JNI bridge, HEIC/JPEG encoders, EXIF recipe tagging, Direct Camera2 capture, `FlashStateMachine`, `RawLensDiscovery`, GLES3 viewfinder, 3D Grain Microscope, Room Negative Vault, or `WorkManager`).

## 1. Display P3 HEIC Export (512×512 Tiled HEIF `grid`, No `MediaFormat` P3 Pitfall)

Android's `MediaFormat.KEY_COLOR_STANDARD` only defines `BT709`, `BT601`, and `BT2020` — **there is no Display P3 constant**. Relying on `MediaMuxer` alone mis-tags Display P3 HEICs.

Required pipeline (`HeicP3Exporter.kt`):
1. **Pass 4 (`output_transform.comp`):** Output full-range 10-bit YUV 4:2:0 (`P010`) computed directly from sRGB-transfer Display P3 RGB using exact full-range matrix coefficients matching the container `nclx` box.
2. **Tiled Hardware Encoding (`512×512` intra tiles):**
   - **`8b` (Default — Samsung Gallery 1:1 Zoom Compatible):** Bayer-dithered from `P010` → `HEVCProfileMain` (`8-bit`). Samsung Gallery's tiled zoom engine (`SimbaDecoderHeif` / `Maruchi`) rejects 10-bit `Main10` tiled zoom (`0x43dd`), so `8b` Display P3 HEIC is the default for crisp 1:1 pinch-to-zoom.
   - **`10b` (Archival):** `HEVCProfileMain10` (`COLOR_FormatYUVP010`) for desktop / Lightroom / wide-gamut archival workflows.
3. **Custom ISOBMFF `grid` Muxer:** Writes `ispe` (`essential = false`), `dimg`, hidden `hvc1` tiles, explicit **Display P3 ICC** `colr` (`prof`) + `colr` (`nclx`: `primaries=12`, `transfer=13`, `matrix=6`, `full_range=1`), `irot`, and `Exif` metadata.
4. **8-bit sRGB JPEG (`JpegSrgbExporter.kt`) & EXIF Recipe Tagging (`exif_builder.cpp`, `ExportExifFormatter.kt`):** Encodes via `libjpeg-turbo` with embedded sRGB ICC profile (`APP2`) and matching EXIF. Both HEIC (8b/10b) and JPEG exports automatically populate EXIF `ImageDescription` (`0x010E`) and `UserComment` (`0x9286`, `ASCII\0\0\0` header) with Film Stock, Lens Profile/Stop, and Push/Pull EV directly from `DarkroomRenderRequest`.

## 2. Direct Camera2 API, Lens Probing & Flash State Machine

- **Do NOT use CameraX.** Use `android.hardware.camera2.*` directly.
- **Strict RAW-Only Lens Policy (`RawLensDiscovery.kt`):**
  - Dynamically discover only lenses reporting `REQUEST_AVAILABLE_CAPABILITIES_RAW` + `ImageFormat.RAW_SENSOR`.
  - Rear capture is intentionally centered on the `1x` main sensor (with `1.52×` / `35mm` non-destructive crop option); telephoto (`3x`/`5x`/`10x`) is restricted by Samsung's Camera2 HAL and excluded (`MAX_BACK_RAW_EQUIV_35MM = 32mm`).
  - Run Android 15+ zero-open `CameraDeviceSetup.isSessionConfigurationSupported` checks + API 29+ `CameraDevice.isSessionConfigurationSupported` + a **`2000 ms` first-frame watchdog** (`Camera2RawController.kt`), auto-hiding and persisting unsupported secondary lenses per `Build.FINGERPRINT` (e.g., Galaxy S25 Edge ultrawide).
- **Flash Precapture State Machine (`FlashStateMachine.kt`):**
  - Supports `Off` / `Auto` / `On` cleanly on `bgHandler`.
  - Runs `CONTROL_AE_PRECAPTURE_TRIGGER_START` TTL metering with temporary `CONTROL_AE_LOCK` bypass, skips pre-flash fast-path on `Auto` when `lastAeState == CONVERGED`, and falls back from manual `FLASH_MODE_SINGLE` to `150 ms` `FLASH_MODE_TORCH` warmup if `CaptureResult.FLASH_STATE != FIRED`.
  - Enforces a **`1500 ms` Samsung HAL precapture watchdog** so the shutter never hangs if precapture stalls.
- **Capture Guarantees & Preview Stream Tuning:**
  - Set `STATISTICS_LENS_SHADING_MAP_MODE = ON` on RAW requests so `DngCreator` emits valid `OpcodeList2` radial GainMaps.
  - On repeating preview requests (`TEMPLATE_PREVIEW`, never `TEMPLATE_STILL_CAPTURE`), explicitly set `EDGE_MODE = EDGE_MODE_OFF` and `NOISE_REDUCTION_MODE = NOISE_REDUCTION_MODE_FAST` when supported, and cap 4:3 preview buffers at `1920` (`1440` fallback) to eliminate ISP sharpening halos and `>2×` non-mipmapped OES aliasing.
  - Pair each `RAW_SENSOR` `Image` with its exact `TotalCaptureResult` via `SENSOR_TIMESTAMP` and capture physical sub-camera EXIF accurately.
  - **Volume-Button Shutter:** Hardware Volume Up/Down triggers shutter strictly when Camera screen is active/resumed/permitted with no blocking modal (`MainActivity.dispatchKeyEvent`), consuming both `ACTION_DOWN` (`repeatCount == 0`) and `ACTION_UP`.
  - **Virtual Film Roll Only & Compatibility Invariants:** Shutter saves immutable linear `.dng` privately to `context.filesDir/negatives/` + snapshots body-level Quartz Date Stamp preferences into Room (`v9`, strictly additive `MIGRATION_7_8` + `MIGRATION_8_9` Recycle Bin `deletedAtMs`, zero destructive migration on v2+, append-only stock/lens ordinals with defensive clamping). Rear `1x` framing defaults to **`23mm` (`1.0×` native)** on first launch and dynamically persists/restores the user's last focal choice via `VaultPreferences.activeCropFactor`.

## 3. Real-Time Viewfinder & Foreground GPU Arbitration

- **Display-Referred 33³ 3D LUT Viewfinder (`bake_lut3d.comp` + `ViewfinderGlRenderer.kt`):** Auto-bakes a display-referred 33³ 3D LUT from Vulkan (preserving stock chromaticity while keeping shadow slope `dOut/dIn ~1.0×` instead of double tone-mapping Samsung's ISP preview) and applies it with `GL_LINEAR` filtering + **Sobel focus peaking** + subtle lens vignette in GLES3.
- **GPU Priority Arbitration (`GpuScheduler`):** Foreground Darkroom scrubbing, Full-Res MC renders, and manual exports hold high priority and yield background thumbnail workers cleanly to keep JVM heap low (`19–50 MB`) and prevent VRAM contention across Galaxy S23–S26 (Adreno & Exynos Xclipse).
