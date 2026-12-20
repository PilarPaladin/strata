# AgX Darkroom — Offline CIE 1931 Spectral Patent Lens Raytracer (`tools/lens-raytrace/`)

Zero-dependency Python 3 offline 3D Snell's-law sequential optical raytracer and C++20 table generator for AgX Darkroom v3.0 **Pass 1.5A/B/C Patent Lens Optics**.

## Verified Primary Patent Prescriptions (All Scaled to 35.0 mm Nominal EFL)

| `LensProfileId` | Lens Name | Primary Patent | Inventors / Assignee | Scale Factor | Verified `f_eff` | Verified `f/#` | Iris Blades | Coating |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `1` (`Summilux35`) | Leica Summilux-M 35mm f/1.4 Pre-ASPH | **US 2,975,673** (Ex. 1, 1961) | Walter Mandler & Erich Wagner (Ernst Leitz Canada) | `35.0` (from `f=1.0`) | `35.14 mm` | `f/1.45` (patent `f/1.4`) | `10` | 1960s Leitz Single-Layer MgF₂ |
| `2` (`SuperSpeed35`) | Arriflex / Zeiss Distagon 35mm T1.3 Super Speed | **US 4,025,169** (Ex. 5, FIG. 4, 1977) | H. Fischer, Erhard Glatzel, W. Jahn, H. Zajadatz (Carl Zeiss) | `35.0` (from `F=1.0`) | `35.00 mm` | `f/1.30` (patent `f/1.3` / `T1.3`) | `3` (Triangular) | Early 1970s Zeiss T\* |
| `3` (`NikkorO35`) | Nikkor-O Auto 35mm f/2 (1965) | **US 3,507,558** (Ex. 1, 1970; JP prio. 1965) | Yoshiyuki Shimizu (Nippon Kogaku K.K.) | `35.0` (from `f=1.0`) | `35.00 mm` | `f/1.93` (patent `f/2.0`) | `7` | 1965 Nikon Single-Layer MgF₂ |
| `4` (`Biogon35`) | Zeiss Biogon 35mm f/2.8 (Zeiss-Opton, Bertele family) | **JP 1955-004837 B** (Ex. 1, 1955; Bertele US 2,084,309 family) | Ludwig Bertele / Carl Zeiss-Opton | `0.35` (from `f=100`) | `34.71 mm` | `f/2.75` (patent `f/2.8`) | `10` | Zeiss T\* Multi-Coating |

## Usage

```powershell
# 1. Regenerate film-core/optics/lens_profiles.{h,cpp} from primary patents
python tools/lens-raytrace/generate_cpp.py

# 2. Run full numerical & optical self-test suite
python tools/lens-raytrace/verify_patents.py
```

## Spectral Color Integrity

- Traces 9 wavelengths (`400–680 nm`, `35 nm` steps) using exact analytical two-term Cauchy dispersion solved directly from each glass's published `(n_d, V_d)` or `(n_e, V_e)`.
- Integrates lateral chromatic aberration against **CIE 1931 2°** $\bar{x},\bar{y},\bar{z}(\lambda)$ white-balanced to **ACEScg (AP1, D60)** and transformed into positive **Hunt-Pointer-Estevez LMS** cone space so:
  - $\sum_k W_{\text{AP1}}(\lambda_k) \equiv (1.0, 1.0, 1.0)$ (strict zero flat-gray DC color cast)
  - Every wavelength has strictly non-negative LMS response (prevents imaginary-primary AP1 blue fringing).
