"""
CIE 1931 2-degree spectral integration, Linear ACEScg (AP1) / LMS transforms,
and glass Cauchy dispersion derived analytically from published (n_d, V_d) or (n_e, V_e).

All constants are primary standard values:
  - CIE 1931 2-deg color matching functions (1931 standard observer, 5 nm grid)
  - CIE D60 illuminant / ACES AP1 white point (SMPTE ST 2065-1 / ACEScg)
  - Fraunhofer spectral lines: d=587.5618 nm, F=486.1327 nm, C=656.2725 nm,
                               e=546.0740 nm, F'=479.9914 nm, C'=643.8469 nm
"""

from __future__ import annotations
import math
from typing import List, Tuple

# Fraunhofer / Hg-Cd reference wavelengths (nm)
LAMBDA_D = 587.5618
LAMBDA_F = 486.1327
LAMBDA_C = 656.2725

LAMBDA_E = 546.0740
LAMBDA_FP = 479.9914
LAMBDA_CP = 643.8469

# 9 spectral sample wavelengths spanning 400..680 nm (35 nm uniform spacing)
SPECTRAL_WAVELENGTHS_NM: Tuple[float, ...] = (
    400.0, 435.0, 470.0, 505.0, 540.0, 575.0, 610.0, 645.0, 680.0
)

# Exact CIE 1931 2-degree standard observer x_bar, y_bar, z_bar at the 9 wavelengths
# Source: CIE 15:2004 / CVRL CIE 1931 2-deg 5 nm table
CIE1931_CMF: Tuple[Tuple[float, float, float], ...] = (
    (0.014310, 0.000396, 0.067850),  # 400 nm
    (0.328500, 0.016840, 1.622960),  # 435 nm
    (0.195360, 0.090980, 1.287640),  # 470 nm
    (0.002400, 0.407300, 0.212300),  # 505 nm
    (0.290400, 0.954000, 0.020300),  # 540 nm
    (0.842500, 0.915400, 0.001800),  # 575 nm
    (1.002600, 0.503000, 0.000340),  # 610 nm
    (0.360800, 0.138200, 0.000010),  # 645 nm
    (0.046770, 0.017000, 0.000000),  # 680 nm
)

# Relative spectral power distribution of CIE D60 daylight at 400..680 nm
# (Smoothly interpolated from CIE S0/S1/S2 basis at 6000K; final weights are
# explicitly white-balanced to exact ACEScg D60 so AP1 neutral white == (1,1,1).)
D60_REL_SPD: Tuple[float, ...] = (
    0.793, 0.960, 1.125, 1.078, 1.036, 0.977, 0.930, 0.879, 0.822
)

# Exact ACEScg (AP1, D60 white point x=0.32168, y=0.33767) matrices
# Source: AMPAS ACES S-2014-004 (ACEScg)
AP1_TO_XYZ: Tuple[Tuple[float, float, float], ...] = (
    (0.6624541811, 0.1340042065, 0.1561876870),
    (0.2722287168, 0.6740817658, 0.0536895174),
    (-0.0055746495, 0.0040607335, 1.0103391003),
)

XYZ_TO_AP1: Tuple[Tuple[float, float, float], ...] = (
    (1.6410233797, -0.3248032942, -0.2364246952),
    (-0.6636628587, 1.6153315917, 0.0167563477),
    (0.0117218943, -0.0082844420, 0.9883948585),
)

# Hunt-Pointer-Estevez (D65/equal-energy) cone fundamentals normalized to ACES D60 white
# so that AP1 (1, 1, 1) -> LMS (1, 1, 1) identically, and every monochromatic
# wavelength in [400, 680] nm has strictly non-negative L, M, S responses!
_HPE_XYZ_TO_LMS_RAW: Tuple[Tuple[float, float, float], ...] = (
    (0.38971, 0.68898, -0.07868),
    (-0.22981, 1.18340, 0.04641),
    (0.00000, 0.00000, 1.00000),
)


def mat3_mul_vec(m: Tuple[Tuple[float, float, float], ...], v: Tuple[float, float, float]) -> Tuple[float, float, float]:
    return (
        m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
        m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
        m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2],
    )


def mat3_mul(a: Tuple[Tuple[float, float, float], ...], b: Tuple[Tuple[float, float, float], ...]) -> Tuple[Tuple[float, float, float], ...]:
    out = []
    for r in range(3):
        row = []
        for c in range(3):
            row.append(a[r][0] * b[0][c] + a[r][1] * b[1][c] + a[r][2] * b[2][c])
        out.append(tuple(row))
    return tuple(out)


def mat3_inv(m: Tuple[Tuple[float, float, float], ...]) -> Tuple[Tuple[float, float, float], ...]:
    a, b, c = m[0]
    d, e, f = m[1]
    g, h, i = m[2]
    det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
    return (
        ((e * i - f * h) / det, (c * h - b * i) / det, (b * f - c * e) / det),
        ((f * g - d * i) / det, (a * i - c * g) / det, (c * d - a * f) / det),
        ((d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det),
    )


# Normalize XYZ -> LMS so ACES D60 white maps to exactly (1.0, 1.0, 1.0)
_D60_XYZ = mat3_mul_vec(AP1_TO_XYZ, (1.0, 1.0, 1.0))
_D60_LMS_RAW = mat3_mul_vec(_HPE_XYZ_TO_LMS_RAW, _D60_XYZ)

XYZ_TO_LMS: Tuple[Tuple[float, float, float], ...] = tuple(
    tuple(_HPE_XYZ_TO_LMS_RAW[r][c] / _D60_LMS_RAW[r] for c in range(3))
    for r in range(3)
)
LMS_TO_XYZ: Tuple[Tuple[float, float, float], ...] = mat3_inv(XYZ_TO_LMS)
AP1_TO_LMS: Tuple[Tuple[float, float, float], ...] = mat3_mul(XYZ_TO_LMS, AP1_TO_XYZ)
LMS_TO_AP1: Tuple[Tuple[float, float, float], ...] = mat3_mul(XYZ_TO_AP1, LMS_TO_XYZ)


def compute_normalized_spectral_weights() -> Tuple[
    List[Tuple[float, float, float]],
    List[Tuple[float, float, float]],
    List[Tuple[float, float, float]],
]:
    """
    Compute exact CIE 1931 spectral integration weights for the 9 wavelengths
    (400..680 nm) white-balanced to ACEScg D60 so that:
      - sum(w_XYZ) == ACES D60 XYZ
      - sum(w_LMS) == (1.0, 1.0, 1.0)
      - sum(w_AP1) == (1.0, 1.0, 1.0) strictly (zero flat-gray color cast).

    Returns (weights_xyz, weights_lms, weights_ap1).
    """
    raw_xyz = [
        (cmf[0] * spd, cmf[1] * spd, cmf[2] * spd)
        for cmf, spd in zip(CIE1931_CMF, D60_REL_SPD)
    ]
    sum_x = sum(v[0] for v in raw_xyz)
    sum_y = sum(v[1] for v in raw_xyz)
    sum_z = sum(v[2] for v in raw_xyz)

    # Exact diagonal white-point calibration to ACES D60 XYZ
    sx = _D60_XYZ[0] / sum_x
    sy = _D60_XYZ[1] / sum_y
    sz = _D60_XYZ[2] / sum_z

    weights_xyz = [(v[0] * sx, v[1] * sy, v[2] * sz) for v in raw_xyz]
    weights_lms = [mat3_mul_vec(XYZ_TO_LMS, v) for v in weights_xyz]
    weights_ap1 = [mat3_mul_vec(XYZ_TO_AP1, v) for v in weights_xyz]
    return weights_xyz, weights_lms, weights_ap1


def refractive_index_cauchy(
    wavelength_nm: float,
    n_ref: float,
    v_ref: float,
    ref_line: str = "d",
) -> float:
    """
    Exact two-term Cauchy dispersion n(lambda) = A + B / lambda^2 solved
    analytically from (n_d, V_d) or (n_e, V_e).

    Parameters:
      wavelength_nm: evaluation wavelength in nm (e.g. 400..680)
      n_ref: refractive index at reference line (1.0 for air)
      v_ref: Abbe number at reference line (ignored if n_ref <= 1.0001)
      ref_line: 'd' (587.56 nm, F=486.13, C=656.27) or 'e' (546.07 nm, F'=479.99, C'=643.85)
    """
    if n_ref <= 1.0001 or v_ref is None or v_ref <= 0.0:
        return 1.0
    if ref_line == "e":
        lam_0, lam_short, lam_long = LAMBDA_E, LAMBDA_FP, LAMBDA_CP
    else:
        lam_0, lam_short, lam_long = LAMBDA_D, LAMBDA_F, LAMBDA_C

    dn = (n_ref - 1.0) / v_ref
    inv_diff = (1.0 / (lam_short * lam_short)) - (1.0 / (lam_long * lam_long))
    B = dn / inv_diff
    A = n_ref - B / (lam_0 * lam_0)
    return A + B / (wavelength_nm * wavelength_nm)


def thin_film_reflectance_single_layer(
    wavelength_nm: float,
    n_glass: float,
    n_coat: float = 1.38,
    design_wavelength_nm: float = 550.0,
) -> float:
    """
    Normal-incidence quarter-wave single-layer (e.g. MgF2, n_coat = 1.38)
    anti-reflection coating reflectance R(lambda) via exact Airy interference formula.
    """
    r1 = (1.0 - n_coat) / (1.0 + n_coat)
    r2 = (n_coat - n_glass) / (n_coat + n_glass)
    # Optical path difference for quarter-wave coating at design_wavelength_nm
    delta = math.pi * (design_wavelength_nm / wavelength_nm)
    cos_d = math.cos(delta)
    num = r1 * r1 + r2 * r2 + 2.0 * r1 * r2 * cos_d
    den = 1.0 + (r1 * r2) ** 2 + 2.0 * r1 * r2 * cos_d
    return max(0.0, min(1.0, num / den))


def coating_reflectance(
    wavelength_nm: float,
    n_glass: float,
    coating_type: str,
) -> float:
    """
    Physical spectral reflectance R(lambda) at an air-glass interface for:
      - 'single_mgf2_leitz': 1960s single-layer MgF2 tuned ~530 nm (Leica Summilux Pre-ASPH, cool-magenta/blue reflex)
      - 'single_mgf2_nikkor': 1965 Nikon single-layer MgF2 tuned ~555 nm (Nikkor-O Auto, amber/cyan vintage reflex)
      - 'zeiss_tstar_early': 1970s early multi-layer Zeiss T* (Arriflex/Zeiss Super Speed, warm amber-gold/magenta reflex)
      - 'zeiss_tstar_modern': Zeiss T* broadband multi-coating (Biogon 35/2.8, very low green/magenta reflex)
    """
    if n_glass <= 1.0001:
        return 0.0
    if coating_type == "single_mgf2_leitz":
        return thin_film_reflectance_single_layer(wavelength_nm, n_glass, n_coat=1.38, design_wavelength_nm=530.0)
    elif coating_type == "single_mgf2_nikkor":
        return thin_film_reflectance_single_layer(wavelength_nm, n_glass, n_coat=1.38, design_wavelength_nm=555.0)
    elif coating_type == "zeiss_tstar_early":
        # Two-band broadband suppression (~0.45% midband, rising warmly in deep red & violet)
        r_single = thin_film_reflectance_single_layer(wavelength_nm, n_glass, n_coat=1.38, design_wavelength_nm=515.0)
        # Early 1970s 3-layer T* suppresses central band ~3.5x vs single MgF2 while keeping warm red/amber edge
        t_factor = 0.24 + 0.14 * ((wavelength_nm - 515.0) / 150.0) ** 2
        if wavelength_nm > 580.0:
            t_factor *= 1.35
        return max(0.0015, min(0.04, r_single * t_factor))
    elif coating_type == "zeiss_tstar_modern":
        # Broadband 7-layer Zeiss T* (~0.20–0.30% average across visible, faint emerald/magenta ends)
        r_single = thin_film_reflectance_single_layer(wavelength_nm, n_glass, n_coat=1.38, design_wavelength_nm=545.0)
        t_factor = 0.14 + 0.08 * ((wavelength_nm - 545.0) / 145.0) ** 2
        return max(0.0010, min(0.02, r_single * t_factor))
    else:
        r0 = ((n_glass - 1.0) / (n_glass + 1.0)) ** 2
        return r0


def coating_ghost_tint_ap1(n_glass_1: float, n_glass_2: float, coating_type: str) -> Tuple[float, float, float]:
    """
    Integrate two-bounce coating reflectance R1(lambda)*R2(lambda) against
    CIE 1931 -> ACEScg AP1 weights, normalized to unit luminance (Y_AP1 = 1.0).
    """
    _, _, weights_ap1 = compute_normalized_spectral_weights()
    acc = [0.0, 0.0, 0.0]
    for wl, w_ap1 in zip(SPECTRAL_WAVELENGTHS_NM, weights_ap1):
        r1 = coating_reflectance(wl, n_glass_1, coating_type)
        r2 = coating_reflectance(wl, n_glass_2, coating_type)
        rr = r1 * r2
        acc[0] += rr * w_ap1[0]
        acc[1] += rr * w_ap1[1]
        acc[2] += rr * w_ap1[2]
    # Clamp any tiny negative from extreme monochromatic ends and normalize to unit AP1 luminance
    acc = [max(1e-6, c) for c in acc]
    lum = 0.2722287168 * acc[0] + 0.6740817658 * acc[1] + 0.0536895174 * acc[2]
    if lum > 1e-12:
        acc = [c / lum for c in acc]
    return (acc[0], acc[1], acc[2])
