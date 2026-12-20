"""
Comprehensive numerical self-test & optical verification suite for AgX Darkroom v3.0
Pass 1.5 Patent Lens Optics.

Verifies:
  1. CIE 1931 spectral weights (400-680 nm) integrate strictly to (1.0, 1.0, 1.0) in AP1 & LMS
  2. LMS cone space non-negativity + zero flat-gray DC color cast
  3. Paraxial EFL = 35.0 mm +/- 2.0 mm for all 4 published optical patents
  4. Entrance pupil matches patent max f/# (f/1.4, f/1.3 T1.3, f/2.0, f/2.8)
  5. Monotonic Brown-Conrady distortion (k1, k2) & Biogon < 0.3% architectural fidelity
  6. Monotonic cos^4(theta) + cat's-eye vignetting across r in [0, 1] for all 6 stops
  7. Differential off-axis sagittal/tangential coma & astigmatism PSF (strictly 0.0 at center)
  8. Energy-conserving 5-level Dual-Kawase SA ("Leica Glow") & veiling-glare mip weights
  9. Top 4-6 two-bounce internal reflection ghosts (unit-luminance AP1 tint, iris blades)
 10. Emitted C++20 files exist and contain zero Android/JNI dependencies
"""

from __future__ import annotations
import math
import os
import sys

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.abspath(os.path.join(SCRIPT_DIR, "..", ".."))
sys.path.insert(0, SCRIPT_DIR)

from dispersion_cie import (
    AP1_TO_LMS,
    CIE1931_CMF,
    LMS_TO_AP1,
    SPECTRAL_WAVELENGTHS_NM,
    XYZ_TO_LMS,
    compute_normalized_spectral_weights,
    mat3_mul,
    mat3_mul_vec,
    refractive_index_cauchy,
)
from patents import get_all_patents
from raytracer import OPTICAL_STOPS_F, bake_lens_profile


def assert_close(val: float, target: float, tol: float, label: str) -> None:
    if abs(val - target) > tol:
        raise AssertionError(f"FAIL [{label}]: got {val:.8f}, expected {target:.8f} +/- {tol}")


def verify_cie_and_ap1_white() -> None:
    print("[1/5] Verifying CIE 1931 spectral integration & Linear ACEScg (AP1) neutral white...")
    w_xyz, w_lms, w_ap1 = compute_normalized_spectral_weights()
    assert len(SPECTRAL_WAVELENGTHS_NM) == 9
    assert SPECTRAL_WAVELENGTHS_NM[0] == 400.0 and SPECTRAL_WAVELENGTHS_NM[-1] == 680.0

    sum_ap1 = [sum(w[c] for w in w_ap1) for c in range(3)]
    sum_lms = [sum(w[c] for w in w_lms) for c in range(3)]
    for c, name in enumerate(("R", "G", "B")):
        assert_close(sum_ap1[c], 1.0, 1e-6, f"AP1 white sum {name}")
    for c, name in enumerate(("L", "M", "S")):
        assert_close(sum_lms[c], 1.0, 1e-6, f"LMS white sum {name}")

    # Verify LMS non-negativity across all 9 monochromatic CIE 1931 wavelengths
    for wl, cmf in zip(SPECTRAL_WAVELENGTHS_NM, CIE1931_CMF):
        lms = mat3_mul_vec(XYZ_TO_LMS, cmf)
        for c in range(3):
            assert lms[c] >= -1e-6, f"Negative LMS response at {wl} nm: {lms}"

    # Verify AP1 <-> LMS roundtrip identity & zero flat-gray DC color shift
    prod = mat3_mul(LMS_TO_AP1, AP1_TO_LMS)
    for r in range(3):
        for c in range(3):
            assert_close(prod[r][c], 1.0 if r == c else 0.0, 1e-6, f"LMS_TO_AP1*AP1_TO_LMS[{r}][{c}]")

    gray_in = (0.18, 0.18, 0.18)
    gray_out = mat3_mul_vec(LMS_TO_AP1, mat3_mul_vec(AP1_TO_LMS, gray_in))
    for c in range(3):
        assert_close(gray_out[c], 0.18, 1e-6, f"Flat-gray AP1 roundtrip ch{c}")

    # Verify Cauchy dispersion reproduces reference n_d/V_d and n_e/V_e identically
    n_d = refractive_index_cauchy(587.5618, 1.71300, 53.9, "d")
    n_f = refractive_index_cauchy(486.1327, 1.71300, 53.9, "d")
    n_c = refractive_index_cauchy(656.2725, 1.71300, 53.9, "d")
    assert_close(n_d, 1.71300, 1e-9, "Cauchy d-line exact")
    assert_close((n_d - 1.0) / (n_f - n_c), 53.9, 1e-7, "Cauchy V_d exact")

    n_e = refractive_index_cauchy(546.0740, 1.78990, 48.0, "e")
    n_fp = refractive_index_cauchy(479.9914, 1.78990, 48.0, "e")
    n_cp = refractive_index_cauchy(643.8469, 1.78990, 48.0, "e")
    assert_close(n_e, 1.78990, 1e-9, "Cauchy e-line exact")
    assert_close((n_e - 1.0) / (n_fp - n_cp), 48.0, 1e-7, "Cauchy V_e exact")
    print(f"      PASS: AP1 white sum = ({sum_ap1[0]:.7f}, {sum_ap1[1]:.7f}, {sum_ap1[2]:.7f}), LMS non-negative & exact roundtrip.")


def verify_all_patents() -> None:
    print("[2/5] Raytracing and verifying all 4 published optical patents...")
    patents = get_all_patents()
    assert len(patents) == 4
    expected_blades = {1: 10, 2: 3, 3: 7, 4: 10}
    baked_map = {}

    for p in patents:
        b = bake_lens_profile(p)
        baked_map[p.enum_name] = b

        # 1. Paraxial EFL = 35.0 mm +/- 2.0 mm
        assert_close(b.paraxial.efl_mm, 35.0, 2.0, f"{p.enum_name} EFL")
        assert b.paraxial.bfl_mm > 5.0, f"{p.enum_name} BFL too small: {b.paraxial.bfl_mm}"

        # 2. Entrance pupil matches patent max f/#
        assert_close(b.paraxial.verified_f_number, p.max_f_number, 0.10, f"{p.enum_name} max f/#")
        assert p.iris_blades == expected_blades[p.profile_id], f"{p.enum_name} blade count mismatch"

        # 3. Monotonic Brown-Conrady radial mapping r_out(r) = r * (1 + k1*r^2 + k2*r^4) on [0, 1]
        for step in range(0, 101):
            r = step / 100.0
            deriv = 1.0 + 3.0 * b.distortion_k1 * (r ** 2) + 5.0 * b.distortion_k2 * (r ** 4)
            assert deriv > 0.5, f"{p.enum_name} non-monotonic distortion at r={r}: deriv={deriv}"

        # 4. Vignetting monotonicity & differential coma/astigmatism core preservation across all 6 stops
        assert len(b.stops) == len(OPTICAL_STOPS_F) == 6
        for st in b.stops:
            assert_close(st.vignetting_lut[0], 1.0, 1e-6, f"{p.enum_name} f/{st.f_number} center vignetting")
            for idx in range(len(st.vignetting_lut) - 1):
                assert st.vignetting_lut[idx] >= st.vignetting_lut[idx + 1] - 1e-6, (
                    f"{p.enum_name} f/{st.f_number} non-monotonic vignetting: {st.vignetting_lut}"
                )
            assert st.vignetting_lut[-1] > 0.05, f"{p.enum_name} f/{st.f_number} dead corner vignetting"

            # Center core strictly preserved (0.0 differential blur -> zero double-convolution)
            assert_close(st.coma_t_sigma_lut[0], 0.0, 1e-9, f"{p.enum_name} f/{st.f_number} center comaT")
            assert_close(st.coma_s_sigma_lut[0], 0.0, 1e-9, f"{p.enum_name} f/{st.f_number} center comaS")
            assert_close(st.coma_skew_lut[0], 0.0, 1e-9, f"{p.enum_name} f/{st.f_number} center comaSkew")
            for val in st.coma_t_sigma_lut + st.coma_s_sigma_lut:
                assert 0.0 <= val < 0.025, f"{p.enum_name} f/{st.f_number} out-of-range coma sigma: {val}"

            # Dual-Kawase 5-level glare weights strictly non-negative & energy conserving
            assert len(st.glare_mip_weights) == 5
            for w in st.glare_mip_weights:
                assert w >= 0.0
            assert sum(st.glare_mip_weights) <= 0.30, (
                f"{p.enum_name} f/{st.f_number} glare weights exceed energy budget: {sum(st.glare_mip_weights)}"
            )
            assert st.veiling_glare >= 0.0
            assert st.spherical_glow_strength >= 0.0

        # 5. Two-bounce internal reflection ghosts (4-6 valid ghosts)
        assert 4 <= len(b.ghosts) <= 6, f"{p.enum_name} ghost count={len(b.ghosts)}"
        for g in b.ghosts:
            assert math.isfinite(g.axis_scale) and abs(g.axis_scale) > 0.05
            assert 0.005 <= g.blur_radius <= 0.65
            assert g.intensity > 0.0
            assert 0.0 <= g.cats_eye_clip <= 1.0
            lum = 0.2722287168 * g.tint_ap1[0] + 0.6740817658 * g.tint_ap1[1] + 0.0536895174 * g.tint_ap1[2]
            assert_close(lum, 1.0, 1e-4, f"{p.enum_name} ghost tint unit luminance")

        print(
            f"      PASS [{p.enum_name:12s}] {p.patent_number:24s} | "
            f"EFL={b.paraxial.efl_mm:6.3f}mm | f/{b.paraxial.verified_f_number:.2f} | "
            f"Dist={b.distortion_max_pct:+6.3f}% | Vig(open/f8)={b.stops[0].vignetting_lut[-1]:.2f}/{b.stops[-1].vignetting_lut[-1]:.2f} | "
            f"LCA={b.lca_edge_um_fc:+6.2f}um | Ghosts={len(b.ghosts)} ({p.iris_blades}b)"
        )

    # Cross-lens physical character assertions
    print("[3/5] Verifying distinct historical optical signatures across the 4 lenses...")
    # Biogon 35mm f/2.8 must have < 0.3% distortion and lowest Zeiss T* veiling glare
    assert abs(baked_map["Biogon35"].distortion_max_pct) < 0.30, "Biogon distortion must be < 0.3%"
    assert baked_map["Biogon35"].stops[0].veiling_glare < baked_map["NikkorO35"].stops[0].veiling_glare
    # Summilux 35/1.4 Pre-ASPH must exhibit strongest wide-open SA "Leica Glow" dropping by f/2.8
    assert baked_map["Summilux35"].stops[0].spherical_glow_strength > 0.05, "Summilux f/1.4 must show Leica Glow"
    assert baked_map["Summilux35"].stops[2].spherical_glow_strength < baked_map["Summilux35"].stops[0].spherical_glow_strength
    # Retrofocus SuperSpeed35 & NikkorO35 must show negative barrel distortion
    assert baked_map["SuperSpeed35"].distortion_max_pct < -1.0, "Distagon retrofocus must show barrel distortion"
    assert baked_map["NikkorO35"].distortion_max_pct < -1.0, "Nikkor-O retrofocus must show barrel distortion"
    print("      PASS: Biogon <0.3% dist + lowest T* glare, Summilux f/1.4 Leica Glow, Distagon/Nikkor retrofocus barrel.")


def verify_cpp_artifacts() -> None:
    print("[4/5] Verifying emitted C++20 header & tables (zero Android/JNI deps)...")
    h_path = os.path.join(REPO_ROOT, "film-core", "optics", "lens_profiles.h")
    cpp_path = os.path.join(REPO_ROOT, "film-core", "optics", "lens_profiles.cpp")
    for p in (h_path, cpp_path):
        assert os.path.isfile(p), f"Missing generated file: {p}"
        txt = open(p, encoding="utf-8").read()
        for forbidden in ("jni.h", "android/", "AAsset", "JNIEnv", "ANativeWindow"):
            assert forbidden not in txt, f"Forbidden Android/JNI dependency '{forbidden}' in {p}"
    h_txt = open(h_path, encoding="utf-8").read()
    for sym in ("NativeOff", "Summilux35", "SuperSpeed35", "NikkorO35", "Biogon35", "interpolateOpticalStop"):
        assert sym in h_txt, f"Missing symbol '{sym}' in lens_profiles.h"
    print("      PASS: lens_profiles.h & lens_profiles.cpp present, clean C++20, zero Android/JNI deps.")


def main() -> int:
    verify_cie_and_ap1_white()
    verify_all_patents()
    verify_cpp_artifacts()
    print("[5/5] ALL PATENT RAYTRACE & OPTICAL PROFILE SELF-TESTS PASSED.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
