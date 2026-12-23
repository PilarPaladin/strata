---
name: vulkan-emulsion-pipeline
description: >-
  Author, compile, profile, and calibrate the Vulkan 1.3 Compute film emulation
  pipeline (Passes 1, 1.5, 2, 3A/3B/3C, 4, adaptive thermal chunking, 3D Grain
  Microscope, Pipeline X-Ray hooks, and Hybrid-vs-MC parity) in film-core/ and tools/film-cli/.
---

# Vulkan 1.3 Film Emulsion Compute Pipeline Runbook (`v0.1.0`)

Use this skill when building or modifying GLSL compute shaders (`film-core/shaders/`), `FilmStockUBO` / `LensProfile` definitions, `TileScheduler`, `microscope_sample.comp`, or `tools/film-cli/`.

## 1. Shader Compilation & UBO Discipline

- Always compile all 12 `.comp` shaders to **SPIR-V 1.5** (`--target-env=vulkan1.3 --target-spv=spv1.5 -O`) at CMake configure/build time via `glslc`:
  - Windows fallback if `VULKAN_SDK` is unset: `%LOCALAPPDATA%\Android\Sdk\ndk\29.0.14206865\shader-tools\windows-x86_64\glslc.exe`
  - SPIR-V 1.5 prevents Adreno SPIR-V 1.6 `LocalSizeId` miscompilation and runs cleanly across Adreno 740/750/830/840 and Exynos AMD Xclipse 940/960.
- Enforce strict **`std140`** alignment on `FilmStockUBO` (`26 × 16 = 416 bytes`) with `static_assert(sizeof(FilmStockUBO) % 16 == 0)` and `alignas(16)` on every `vec3`/`vec4`/matrix member in C++.
- Intermediate pass storage images use **`VK_FORMAT_R16G16B16A16_SFLOAT`** (`rgba16f`); Pass 3B Nutting accumulator uses **`VK_FORMAT_R32G32B32A32_SFLOAT`** (`rgba32f`); internal math, `log10(E)`, PSF accumulation, and PRNG state stay strictly in **`FP32` / `uint32`**.

## 2. Linear ACEScg (AP1) Pipeline Stages

1. **Pass 1 (`demosaic.comp`):** Dual-format Bayer CFA / Samsung DNG 1.7 JPEG-XL `LinearRaw` → pre-demosaic `OpcodeList2` GainMap → highlight recovery → Linear ACEScg (AP1), cached full-res in VRAM. Supports **Assisted (Stock-Native)** and **Pure Analog + CMY Enlarger** WB modes.
2. **Pass 1.5 (`lens_core.comp`, `lens_glare_mip.comp`, `lens_ghosts.comp`):** Offline CIE 1931 spectral (`400–680 nm`) Snell's-law ray-traced patent lens profiles (`film-core/optics/lens_profiles.cpp`): distortion, lateral chromatic aberration, vignetting, field-varying coma, multi-scale veiling glare, and optical surface ghosts. Exact identity bypass when `Native (Off)`.
3. **Pass 2 (`halation.comp`):** Resolution-independent dual-radius red-orange halation backscatter through the film base.
4. **Pass 3A (`emulsion_hybrid.comp`) vs. Pass 3B (`emulsion_montecarlo.comp`) + Pass 3C (`dir_diffusion.comp`):**
   - **Pass 3A (Hybrid):** MC-calibrated 3-stratum Nutting/Beer-Lambert analytical H&D curves + resolution-independent Selwyn grain.
   - **Pass 3B (Direct Monte Carlo):** 1:1 physical 35mm micron simulation (`24,000 µm` short edge; **`16.18B` full-frame crystal lattice** on `4080×3060` 12.48 MP Portra 400, crop-scaled to active region): stateless PCG32 3×3 neighborhood dye clouds, 3 speed strata with Beer-Lambert depth attenuation, log-normal radii (`r²` T-grain vs. `r³` cubic Tri-X), exact Erlang-4 / Gamma(4,1) Poisson photon arrival threshold + spontaneous fog, and per-layer Push/Pull developer kinetics (depth-coupled cool-to-warm crossover, exact no-op at `0.0` and neutral grayscale on `Tri-X 400`).
   - **Pass 3C (`dir_diffusion.comp`):** Shared 3×3 spatial inter-layer DIR coupler inhibition + intra-layer Mackie-line edge acutance.
5. **Pass 4 (`output_transform.comp`):** Bleach Bypass (retained metallic silver), CMY enlarger filtration, filmic print/slide curve, AgX-style highlight inset, soft ACEScg → Display P3 / sRGB gamut mapping, Pipeline X-Ray visualization, and `P010` / `RGBA8` output.
6. **Auxiliary Shaders:** `bake_lut3d.comp` (33³ live viewfinder LUT) and `microscope_sample.comp` (3D Grain Microscope crystal slab sampler sharing Pass 3B's exact PCG32 + Erlang-4 + per-layer fog physics).

## 3. Adaptive Thermal / TDR Chunking (`TileScheduler`)

- **TDR Safety across Adreno 740–840 & Xclipse 940–960:** Never dispatch a full 12.5 MP Monte Carlo frame in one `vkQueueSubmit`.
- `TileScheduler` dynamically targets **`65–85 ms` per submit** (`kTargetSubmitMs = 75.0f`, `kWarmupTargetMs = 45.0f`, scale-up `< 55 ms`, immediate scale-down `> 100 ms`) using live `VkQueryPool` GPU timestamps, with fence waits and atomic cancellation checks between submits:
  - `executeProgressiveBath()`: Coupled depth + kinetics full-frame passes for interactive Darkroom progressive development.
  - `executeAdaptiveTiles()`: Hidden `128×128` tile + adaptive crystal-slice chunking for full-res export.

## 4. Hybrid-vs-MC-vs-Microscope Parity & Calibration

- Any photochemistry change (e.g., Push/Pull kinetics, chemical fog, coupler saturation) MUST live in shared helpers inside `common_ubo.glsl` and be mirrored identically across `evalHybridRawFraction`, `emulsion_montecarlo.comp`, `microscope_sample.comp`, and `pass_microscope_lut.cpp`.
- Recalibrate analytical H&D curves via `tools/film-cli --calibrate-stock <name>` whenever base crystal parameters change, preserving verified Hybrid-vs-MC parity (RMSE `0.0081–0.0125`).
