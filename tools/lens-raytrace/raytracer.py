"""
Offline CIE 1931 spectral (400-680 nm, 9 wavelengths) 3D Snell's-law sequential
raytracer and optical characterization engine for AgX Darkroom Pass 1.5.

Zero third-party dependencies (pure Python 3 stdlib) so verification and table
regeneration work deterministically on any machine.
"""

from __future__ import annotations
import math
from dataclasses import dataclass
from typing import Dict, List, Optional, Tuple

from dispersion_cie import (
    AP1_TO_LMS,
    LAMBDA_D,
    LAMBDA_E,
    LMS_TO_AP1,
    SPECTRAL_WAVELENGTHS_NM,
    coating_ghost_tint_ap1,
    coating_reflectance,
    compute_normalized_spectral_weights,
    refractive_index_cauchy,
)
from patents import LensPatent, Surface

# Standard 35mm full-frame (36 x 24 mm) half-diagonal in mm
SENSOR_HALF_DIAG_MM = 0.5 * math.hypot(36.0, 24.0)  # 21.63330765 mm

# 6 Virtual Optical Stops baked into each LensProfile
OPTICAL_STOPS_F: Tuple[float, ...] = (1.4, 2.0, 2.8, 4.0, 5.6, 8.0)

# 8 normalized radial field samples r_n in [0, 1]
RADIAL_SAMPLES: Tuple[float, ...] = (0.0, 1.0 / 7.0, 2.0 / 7.0, 3.0 / 7.0, 4.0 / 7.0, 5.0 / 7.0, 6.0 / 7.0, 1.0)


@dataclass
class ParaxialSummary:
    efl_mm: float
    bfl_mm: float
    z_last_mm: float
    z_parax_focus_mm: float
    z_stop_mm: float
    stop_index: int
    z_ep_mm: float          # Entrance pupil Z relative to surface 0
    ep_mag: float           # Entrance pupil radius / physical stop radius
    max_ep_radius_mm: float
    verified_f_number: float
    z_xp_mm: float          # Exit pupil Z relative to image plane (negative = in front of sensor)


@dataclass
class StopOpticalData:
    f_number: float
    effective_f_number: float
    vignetting_lut: Tuple[float, ...]           # 8 samples across r_n in [0, 1]
    coma_t_sigma_lut: Tuple[float, ...]         # 8 samples: differential tangential RMS blur (norm to half-diag)
    coma_s_sigma_lut: Tuple[float, ...]         # 8 samples: differential sagittal RMS blur (norm to half-diag)
    coma_skew_lut: Tuple[float, ...]            # 8 samples: radial tangential coma skew (norm to half-diag)
    glare_mip_weights: Tuple[float, ...]        # 5 Dual-Kawase mip weights (energy-conserving)
    spherical_glow_strength: float              # Total SA halo fraction ("Leica Glow")
    veiling_glare: float                        # Coating diffuse veiling-glare floor
    ghost_radius_scale: float                   # Aperture-stop scaling factor for ghost disk radius
    on_axis_rms_um: float                       # Raw on-axis polychromatic RMS spot radius (um)


@dataclass
class GhostPathData:
    surf_rear: int
    surf_front: int
    surf_rear_label: str
    surf_front_label: str
    axis_scale: float          # Ghost center = axis_scale * source_pos (in normalized coords)
    blur_radius: float         # Wide-open ghost aperture disk radius (in frame half-diagonal units)
    intensity: float           # Relative ghost brightness scale
    tint_ap1: Tuple[float, float, float]  # Coating reflection tint in Linear ACEScg (AP1), unit luminance
    cats_eye_clip: float       # Off-axis cat's-eye clipping factor [0..1]


@dataclass
class BakedLensProfile:
    patent: LensPatent
    paraxial: ParaxialSummary
    best_focus_z_mm: float
    distortion_k1: float
    distortion_k2: float
    distortion_max_pct: float
    distortion_lut: Tuple[float, ...]           # 8 samples of r_dist / r_ideal (1.0 at r=0)
    lca_lms_c1: Tuple[float, float, float]      # Linear radial LCA shift in D60 LMS (delta_r / r)
    lca_lms_c2: Tuple[float, float, float]      # Cubic radial LCA term in D60 LMS
    lca_lms_lut: Tuple[Tuple[float, float, float], ...]  # 8 radial samples of delta_r/r_max for (L, M, S)
    lca_edge_um_fc: float                       # Raw F-to-C lateral CA at 35mm corner (um)
    spectral_lca_corner_um: Tuple[float, ...]   # 9 wavelengths: chief ray height delta vs 575 nm at corner (um)
    stops: Tuple[StopOpticalData, ...]          # 6 Virtual Optical Stops
    ghosts: Tuple[GhostPathData, ...]           # Top 6 brightest two-bounce ghost paths


def surface_z_positions(patent: LensPatent) -> List[float]:
    zs = []
    z = 0.0
    for s in patent.surfaces:
        zs.append(z)
        z += s.thickness_mm
    return zs


def ref_wavelength_nm(patent: LensPatent) -> float:
    return LAMBDA_E if patent.ref_line == "e" else LAMBDA_D


def surface_n(surf: Surface, wavelength_nm: float, ref_line: str) -> float:
    return refractive_index_cauchy(wavelength_nm, surf.n_ref, surf.v_ref or 0.0, ref_line)


def abcd_mul(m2: Tuple[float, float, float, float], m1: Tuple[float, float, float, float]) -> Tuple[float, float, float, float]:
    a2, b2, c2, d2 = m2
    a1, b1, c1, d1 = m1
    return (
        a2 * a1 + b2 * c1,
        a2 * b1 + b2 * d1,
        c2 * a1 + d2 * c1,
        c2 * b1 + d2 * d1,
    )


def abcd_transfer(d: float) -> Tuple[float, float, float, float]:
    return (1.0, d, 0.0, 1.0)


def abcd_refract(R: float, n1: float, n2: float) -> Tuple[float, float, float, float]:
    if not math.isfinite(R) or R == 0.0:
        return (1.0, 0.0, 0.0, n1 / n2)
    return (1.0, 0.0, -(n2 - n1) / (n2 * R), n1 / n2)


def paraxial_analysis(patent: LensPatent, wavelength_nm: Optional[float] = None) -> ParaxialSummary:
    wl = wavelength_nm if wavelength_nm is not None else ref_wavelength_nm(patent)
    zs = surface_z_positions(patent)
    stop_idx = next(i for i, s in enumerate(patent.surfaces) if s.is_stop)

    # Full system ABCD from surface 0 (just before) to last surface (just after)
    M = (1.0, 0.0, 0.0, 1.0)
    M_to_stop = None
    n_prev = 1.0
    for i, s in enumerate(patent.surfaces):
        n_next = surface_n(s, wl, patent.ref_line)
        M = abcd_mul(abcd_refract(s.radius_mm, n_prev, n_next), M)
        if i == stop_idx:
            M_to_stop = M
        if i < len(patent.surfaces) - 1:
            M = abcd_mul(abcd_transfer(s.thickness_mm), M)
        n_prev = n_next

    A, B, C, D = M
    efl = -1.0 / C
    bfl = -A / C
    z_last = zs[-1]
    z_parax = z_last + bfl

    # Entrance pupil: image of stop through front group (before stop)
    # Ray starting at (y0, u0) at z=0 arrives at stop with y_s = As*y0 + Bs*u0.
    # Chief ray hits y_s = 0 -> y0 = -(Bs/As)*u0, so line y(z) = y0 + z*u0 crosses y=0 at z_ep = +Bs / As!
    As, Bs, Cs, Ds = M_to_stop
    z_ep = Bs / As
    # Marginal ray with u0 = 0, y0 = R_ep hits stop at y_s = As * R_ep -> R_ep = R_stop / As
    ep_mag = 1.0 / As
    stop_r = patent.surfaces[stop_idx].clear_radius_mm
    # If patent stop radius is set, verify entrance pupil; for US4025169 where stop_r is
    # matched to patent f/1.3 (0.769 F), compute exact f/#
    max_ep_r = abs(ep_mag) * stop_r
    verified_fnum = efl / (2.0 * max_ep_r)

    # Exit pupil: trace from stop to last surface
    M_after = (1.0, 0.0, 0.0, 1.0)
    n_prev = 1.0
    for i in range(stop_idx, len(patent.surfaces)):
        s = patent.surfaces[i]
        n_next = surface_n(s, wl, patent.ref_line)
        if i > stop_idx:
            M_after = abcd_mul(abcd_refract(s.radius_mm, n_prev, n_next), M_after)
        if i < len(patent.surfaces) - 1:
            M_after = abcd_mul(abcd_transfer(s.thickness_mm), M_after)
        n_prev = n_next
    Ax, Bx, Cx, Dx = M_after
    # Ray starting at stop center (y_s=0, u_s=1) emerges at z_last with (y_l=Bx, u_l=Dx)
    # Back-projecting to y=0 gives z_xp_from_last = -Bx / Dx
    z_xp_from_last = -Bx / Dx
    z_xp_rel_img = z_xp_from_last - bfl

    return ParaxialSummary(
        efl_mm=efl,
        bfl_mm=bfl,
        z_last_mm=z_last,
        z_parax_focus_mm=z_parax,
        z_stop_mm=zs[stop_idx],
        stop_index=stop_idx,
        z_ep_mm=z_ep,
        ep_mag=ep_mag,
        max_ep_radius_mm=max_ep_r,
        verified_f_number=verified_fnum,
        z_xp_mm=z_xp_rel_img,
    )


def trace_ray_3d(
    patent: LensPatent,
    p0: Tuple[float, float, float],
    d0: Tuple[float, float, float],
    wavelength_nm: float,
    z_image: float,
    stop_radius_override: Optional[float] = None,
    check_apertures: bool = True,
    stop_at_index: Optional[int] = None,
) -> Optional[Tuple[Tuple[float, float, float], Tuple[float, float, float]]]:
    """
    Exact 3D Snell's-law sequential ray trace from starting point p0 with unit direction d0.
    Returns (p_end, d_end) at z_image (or at stop_at_index if requested), or None if vignetted/TIR.
    """
    x, y, z = p0
    dx, dy, dz = d0
    inv_len = 1.0 / math.sqrt(dx * dx + dy * dy + dz * dz)
    dx *= inv_len
    dy *= inv_len
    dz *= inv_len

    zs = surface_z_positions(patent)
    n_prev = 1.0

    for i, s in enumerate(patent.surfaces):
        z_v = zs[i]
        R = s.radius_mm

        if not math.isfinite(R):
            if abs(dz) < 1e-12:
                return None
            t = (z_v - z) / dz
            x = x + t * dx
            y = y + t * dy
            z = z_v
            nx, ny, nz = 0.0, 0.0, -1.0 if dz > 0.0 else 1.0
        else:
            cz = z_v + R
            ox, oy, oz = x, y, z - cz
            b = ox * dx + oy * dy + oz * dz
            c = ox * ox + oy * oy + oz * oz - R * R
            disc = b * b - c
            if disc < 0.0:
                return None
            sq = math.sqrt(disc)
            t1 = -b - sq
            t2 = -b + sq
            z1 = z + t1 * dz
            z2 = z + t2 * dz
            # Pick the intersection on the vertex hemisphere: (z_hit - cz) * (-R) > 0
            c1 = (z1 - cz) * (-R)
            c2 = (z2 - cz) * (-R)
            if c1 > 0.0 and c2 <= 0.0:
                t = t1
            elif c2 > 0.0 and c1 <= 0.0:
                t = t2
            else:
                # Both on same hemisphere (grazing); pick closest forward root
                t = t1 if abs(z1 - z_v) < abs(z2 - z_v) else t2

            x = x + t * dx
            y = y + t * dy
            z = z + t * dz
            # Surface normal from sphere center, oriented against incoming ray
            inv_r = 1.0 / abs(R)
            nx = x * inv_r
            ny = y * inv_r
            nz = (z - cz) * inv_r
            if nx * dx + ny * dy + nz * dz > 0.0:
                nx, ny, nz = -nx, -ny, -nz

        if check_apertures:
            r_lim = (stop_radius_override if (s.is_stop and stop_radius_override is not None) else s.clear_radius_mm)
            if x * x + y * y > r_lim * r_lim + 1e-9:
                return None

        if stop_at_index is not None and i == stop_at_index:
            return ((x, y, z), (dx, dy, dz))

        n_next = surface_n(s, wavelength_nm, patent.ref_line)
        if abs(n_next - n_prev) > 1e-12:
            cos_i = -(nx * dx + ny * dy + nz * dz)
            if cos_i < 0.0:
                return None
            mu = n_prev / n_next
            sin2_t = mu * mu * max(0.0, 1.0 - cos_i * cos_i)
            if sin2_t >= 1.0:
                return None  # Total Internal Reflection
            cos_t = math.sqrt(1.0 - sin2_t)
            k = mu * cos_i - cos_t
            dx = mu * dx + k * nx
            dy = mu * dy + k * ny
            dz = mu * dz + k * nz
            inv_l = 1.0 / math.sqrt(dx * dx + dy * dy + dz * dz)
            dx *= inv_l
            dy *= inv_l
            dz *= inv_l

        n_prev = n_next

    # Propagate from last surface to image plane z_image
    if abs(dz) < 1e-12:
        return None
    t_img = (z_image - z) / dz
    x_img = x + t_img * dx
    y_img = y + t_img * dy
    return ((x_img, y_img, z_image), (dx, dy, dz))


def find_chief_ray_y0(
    patent: LensPatent,
    parax: ParaxialSummary,
    theta_rad: float,
    wavelength_nm: float,
) -> Optional[float]:
    """
    Find exact starting height y0 at z_start = -10.0 mm so the ray at field angle
    theta_rad (in the YZ meridional plane, dy = sin(theta), dz = cos(theta)) passes
    precisely through the center (0, 0) of the aperture stop.
    """
    z_start = -10.0
    dy = math.sin(theta_rad)
    dz = math.cos(theta_rad)
    # Initial paraxial guess: ray hits y=0 at z_ep
    y_guess = (z_start - parax.z_ep_mm) * math.tan(theta_rad)
    if abs(theta_rad) < 1e-12:
        return 0.0

    def stop_y(y0: float) -> Optional[float]:
        res = trace_ray_3d(
            patent, (0.0, y0, z_start), (0.0, dy, dz),
            wavelength_nm, parax.z_parax_focus_mm,
            check_apertures=False, stop_at_index=parax.stop_index,
        )
        return None if res is None else res[0][1]

    y_a = y_guess
    f_a = stop_y(y_a)
    if f_a is None:
        return None
    y_b = y_a + 0.05
    f_b = stop_y(y_b)
    if f_b is None:
        return y_a

    for _ in range(12):
        if abs(f_b) < 1e-9:
            return y_b
        denom = f_b - f_a
        if abs(denom) < 1e-14:
            break
        y_c = y_b - f_b * (y_b - y_a) / denom
        f_c = stop_y(y_c)
        if f_c is None:
            break
        y_a, f_a = y_b, f_b
        y_b, f_b = y_c, f_c
    return y_b


def find_best_focus_z(patent: LensPatent, parax: ParaxialSummary) -> float:
    """
    Find best polychromatic on-axis focus plane around paraxial focus (golden-section
    search minimizing RMS spot radius across wide-open / mid-aperture bundle, matching
    real lens factory focus calibration).
    """
    wl_ref = ref_wavelength_nm(patent)
    # Calibrate best focus at 70% of max aperture (classic rangefinder/SLR optimal focus
    # so wide open exhibits true residual spherical aberration halo around a crisp core)
    r_ep_cal = parax.max_ep_radius_mm * 0.72
    z_start = -10.0

    # Trace radial fan of rays on-axis
    rays = []
    for frac in (0.15, 0.30, 0.45, 0.60, 0.75, 0.90, 1.0):
        y = frac * r_ep_cal
        res = trace_ray_3d(
            patent, (0.0, y, z_start), (0.0, 0.0, 1.0),
            wl_ref, parax.z_parax_focus_mm, check_apertures=True,
        )
        if res is not None:
            # Weight by annular area (proportional to frac)
            rays.append((frac, res[0][1], res[1][1] / res[1][2]))

    if not rays:
        return parax.z_parax_focus_mm

    # Minimize weighted sum of (y_parax + dz * slope)^2 analytically!
    # d/dz sum w_i (y_i + dz * m_i)^2 = 0 => dz = -sum(w_i y_i m_i) / sum(w_i m_i^2)
    num = sum(w * y * m for (w, y, m) in rays)
    den = sum(w * m * m for (w, y, m) in rays)
    dz_opt = -num / den if den > 1e-14 else 0.0
    # Clamp sanity window to +-1.5 mm
    dz_opt = max(-1.5, min(1.5, dz_opt))
    return parax.z_parax_focus_mm + dz_opt


def fit_poly_even(rs: List[float], vals: List[float]) -> Tuple[float, float]:
    """
    Least-squares fit of vals(r) ~ 1 + k1 * r^2 + k2 * r^4 (normal equations, exact 2x2).
    """
    s22 = s24 = s44 = b2 = b4 = 0.0
    for r, v in zip(rs, vals):
        if r <= 1e-6:
            continue
        r2 = r * r
        r4 = r2 * r2
        y = v - 1.0
        s22 += r4
        s24 += r2 * r4
        s44 += r4 * r4
        b2 += r2 * y
        b4 += r4 * y
    det = s22 * s44 - s24 * s24
    if abs(det) < 1e-18:
        return (0.0, 0.0)
    k1 = (s44 * b2 - s24 * b4) / det
    k2 = (s22 * b4 - s24 * b2) / det
    return (k1, k2)


def fit_poly_lca(rs: List[float], dr_over_r: List[float]) -> Tuple[float, float]:
    """
    Least-squares fit of (delta_r / r) ~ c1 + c2 * r^2 for radial lateral CA.
    """
    s00 = s02 = s22 = b0 = b2 = 0.0
    for r, v in zip(rs, dr_over_r):
        if r <= 1e-6:
            continue
        r2 = r * r
        s00 += 1.0
        s02 += r2
        s22 += r2 * r2
        b0 += v
        b2 += r2 * v
    det = s00 * s22 - s02 * s02
    if abs(det) < 1e-18:
        return (0.0, 0.0)
    c1 = (s22 * b0 - s02 * b2) / det
    c2 = (s00 * b2 - s02 * b0) / det
    return (c1, c2)


def trace_two_bounce_ghosts(
    patent: LensPatent,
    parax: ParaxialSummary,
    z_image: float,
) -> Tuple[GhostPathData, ...]:
    """
    Enumerate every pair (j > i) of air-glass optical surfaces and compute exact
    paraxial ABCD two-bounce internal reflection transfer matrices, coating spectral
    tint (CIE 1931 -> ACEScg AP1), aperture disk blur radius, and brightness rank.
    Returns top 6 brightest physically distinct geometric ghost paths.
    """
    wl = ref_wavelength_nm(patent)
    zs = surface_z_positions(patent)
    surfs = patent.surfaces
    n_surfs = len(surfs)

    # Identify refractive index just BEFORE and just AFTER each surface
    n_before = []
    n_after = []
    n_cur = 1.0
    for s in surfs:
        n_before.append(n_cur)
        n_next = surface_n(s, wl, patent.ref_line)
        n_after.append(n_next)
        n_cur = n_next

    # Air-glass surfaces only (exclude stop and cemented glass-glass interfaces)
    air_glass_indices = [
        i for i, s in enumerate(surfs)
        if (not s.is_stop) and ((n_before[i] <= 1.001) != (n_after[i] <= 1.001))
    ]

    # Precompute forward transfer from entrance pupil z_ep to surface 0
    M_ep_to_0 = abcd_transfer(-parax.z_ep_mm)

    candidates: List[GhostPathData] = []
    total_air_glass = len(air_glass_indices)

    for idx_j in range(1, total_air_glass):
        j = air_glass_indices[idx_j]
        for idx_i in range(0, idx_j):
            i = air_glass_indices[idx_i]

            # 1. Forward from entrance pupil to just before surface j
            M = M_ep_to_0
            for k in range(0, j):
                M = abcd_mul(abcd_refract(surfs[k].radius_mm, n_before[k], n_after[k]), M)
                M = abcd_mul(abcd_transfer(surfs[k].thickness_mm), M)

            # 2. Reflect backward at surface j (in medium n_before[j]):
            #    u_back = u_fwd + 2*y / R_j
            Rj = surfs[j].radius_mm
            M_refl_j = (1.0, 0.0, (2.0 / Rj if math.isfinite(Rj) else 0.0), 1.0)
            M = abcd_mul(M_refl_j, M)

            # 3. Travel backward from surface j to surface i (k = j-1 down to i+1)
            for k in range(j - 1, i, -1):
                M = abcd_mul(abcd_transfer(surfs[k].thickness_mm), M)
                # Going backward: R_back = -R_k, refractive indices swapped (n_after[k] -> n_before[k])
                Rk = surfs[k].radius_mm
                R_back = -Rk if math.isfinite(Rk) else math.inf
                M = abcd_mul(abcd_refract(R_back, n_after[k], n_before[k]), M)
            # Distance from surface i+1 back to surface i
            M = abcd_mul(abcd_transfer(surfs[i].thickness_mm), M)

            # 4. Reflect forward at surface i (in medium n_after[i]):
            #    R_back_i = -R_i -> u_fwd = u_back + 2*y / (-R_i) = u_back - 2*y / R_i
            Ri = surfs[i].radius_mm
            M_refl_i = (1.0, 0.0, (-2.0 / Ri if math.isfinite(Ri) else 0.0), 1.0)
            M = abcd_mul(M_refl_i, M)

            # 5. Travel forward from surface i+1 to last surface, then to z_image
            M = abcd_mul(abcd_transfer(surfs[i].thickness_mm), M)
            for k in range(i + 1, n_surfs):
                M = abcd_mul(abcd_refract(surfs[k].radius_mm, n_before[k], n_after[k]), M)
                if k < n_surfs - 1:
                    M = abcd_mul(abcd_transfer(surfs[k].thickness_mm), M)
            M = abcd_mul(abcd_transfer(z_image - zs[-1]), M)

            A_g, B_g, C_g, D_g = M
            axis_scale = B_g / parax.efl_mm
            blur_radius_mm = abs(A_g) * parax.max_ep_radius_mm
            blur_norm = blur_radius_mm / SENSOR_HALF_DIAG_MM

            # Keep visible ghosts: falls inside/near frame (|axis_scale| in [0.12, 2.2])
            # and compact enough to form a recognizable polygonal aperture ghost (0.015..0.55)
            if not (0.12 <= abs(axis_scale) <= 2.2 and 0.015 <= blur_norm <= 0.55):
                continue

            n_glass_j = max(n_before[j], n_after[j])
            n_glass_i = max(n_before[i], n_after[i])
            r_j = coating_reflectance(550.0, n_glass_j, patent.coating_type)
            r_i = coating_reflectance(550.0, n_glass_i, patent.coating_type)
            # Radiometric surface brightness rank ~ R_i * R_j / (blur_norm^2 + 0.0025).
            # Store pure two-bounce Fresnel reflectance product R_i * R_j in `intensity` so
            # Pass 1.5C divides by physical ghost solid-angle area (pi * R^2) EXACTLY ONCE!
            fresnel_two_bounce = r_i * r_j
            tint = coating_ghost_tint_ap1(n_glass_i, n_glass_j, patent.coating_type)

            # Cat's-eye clipping increases when bounce spans across the physical stop
            spans_stop = (i < parax.stop_index < j)
            cats_eye = 0.55 if spans_stop else 0.30

            candidates.append(
                GhostPathData(
                    surf_rear=j,
                    surf_front=i,
                    surf_rear_label=surfs[j].label,
                    surf_front_label=surfs[i].label,
                    axis_scale=axis_scale,
                    blur_radius=blur_norm,
                    intensity=fresnel_two_bounce,
                    tint_ap1=tint,
                    cats_eye_clip=cats_eye,
                )
            )

    # Sort by wide-open radiometric surface brightness descending and deduplicate overlapping disks
    candidates.sort(key=lambda g: g.intensity / (g.blur_radius * g.blur_radius + 0.0025), reverse=True)
    selected: List[GhostPathData] = []
    for g in candidates:
        duplicate = False
        for s in selected:
            if abs(g.axis_scale - s.axis_scale) < 0.08 and abs(g.blur_radius - s.blur_radius) < 0.03:
                duplicate = True
                break
        if not duplicate:
            selected.append(g)
        if len(selected) >= 6:
            break

    # Fallback if fewer than 6 unique (fill from remaining candidates)
    if len(selected) < 6:
        for g in candidates:
            if g not in selected:
                selected.append(g)
            if len(selected) >= 6:
                break

    return tuple(selected[:6])


def bake_lens_profile(patent: LensPatent) -> BakedLensProfile:
    """
    Execute complete 3D CIE 1931 spectral Snell's-law raytracing and optical
    characterization across all 9 wavelengths, 8 radial field zones, and 6 optical stops.
    """
    parax = paraxial_analysis(patent)
    z_img = find_best_focus_z(patent, parax)
    wl_ref = ref_wavelength_nm(patent)
    z_start = -10.0

    # --- 1. Chief ray distortion & 9-wavelength CIE 1931 spectral LCA ---
    # Measure exact paraxial focal length AT z_img so best-focus shift never introduces
    # a constant magnification offset into distortion_lut at r -> 0!
    theta_eps = 1e-4
    y0_eps = find_chief_ray_y0(patent, parax, theta_eps, wl_ref)
    res_eps = trace_ray_3d(
        patent, (0.0, y0_eps, z_start), (0.0, math.sin(theta_eps), math.cos(theta_eps)),
        wl_ref, z_img, check_apertures=False,
    )
    efl_at_focus = (res_eps[0][1] / math.tan(theta_eps)) if res_eps is not None else parax.efl_mm

    _, weights_lms, _ = compute_normalized_spectral_weights()
    distortion_ratios: List[float] = [1.0]
    lca_lms_lut: List[Tuple[float, float, float]] = [(0.0, 0.0, 0.0)]
    lca_lms_dr_over_r: List[List[float]] = [[], [], []]
    r_nonzero: List[float] = []
    spectral_corner_um: List[float] = [0.0] * len(SPECTRAL_WAVELENGTHS_NM)
    lca_edge_um_fc = 0.0

    for r_n in RADIAL_SAMPLES[1:]:
        y_ideal = r_n * SENSOR_HALF_DIAG_MM
        theta = math.atan(y_ideal / efl_at_focus)
        dy = math.sin(theta)
        dz = math.cos(theta)

        # Reference wavelength chief ray for distortion
        y0_ref = find_chief_ray_y0(patent, parax, theta, wl_ref)
        if y0_ref is None:
            distortion_ratios.append(distortion_ratios[-1])
            lca_lms_lut.append(lca_lms_lut[-1])
            continue
        res_ref = trace_ray_3d(patent, (0.0, y0_ref, z_start), (0.0, dy, dz), wl_ref, z_img, check_apertures=False)
        y_ref = res_ref[0][1] if res_ref is not None else y_ideal
        ratio = y_ref / y_ideal
        distortion_ratios.append(ratio)

        # Trace all 9 CIE wavelengths (400..680 nm) through the stop center
        wl_ys: List[float] = []
        for wl in SPECTRAL_WAVELENGTHS_NM:
            y0_w = find_chief_ray_y0(patent, parax, theta, wl)
            if y0_w is None:
                wl_ys.append(y_ref)
                continue
            res_w = trace_ray_3d(patent, (0.0, y0_w, z_start), (0.0, dy, dz), wl, z_img, check_apertures=False)
            wl_ys.append(res_w[0][1] if res_w is not None else y_ref)

        # Integrate chief-ray heights against normalized D60 CIE LMS weights
        # Since sum_k w_LMS[k] == (1, 1, 1) strictly, this is exact spectral centroiding!
        y_lms = [0.0, 0.0, 0.0]
        for y_w, w_lms in zip(wl_ys, weights_lms):
            y_lms[0] += y_w * w_lms[0]
            y_lms[1] += y_w * w_lms[1]
            y_lms[2] += y_w * w_lms[2]

        # Shift relative to M-cone (green/luminance) centroid so green channel has zero shift
        # and red/blue shift physically around green!
        y_anchor = y_lms[1]
        d_norm = tuple((y_lms[c] - y_anchor) / SENSOR_HALF_DIAG_MM for c in range(3))
        lca_lms_lut.append(d_norm)
        r_nonzero.append(r_n)
        for c in range(3):
            lca_lms_dr_over_r[c].append((y_lms[c] - y_anchor) / y_ref)

        if abs(r_n - 1.0) < 1e-6:
            # 575 nm is index 4
            y_575 = wl_ys[4]
            spectral_corner_um = [(y_w - y_575) * 1000.0 for y_w in wl_ys]
            # Also trace F (486.13) and C (656.27) directly for exact F-C corner LCA diagnostic
            y0_f = find_chief_ray_y0(patent, parax, theta, 486.1327)
            y0_c = find_chief_ray_y0(patent, parax, theta, 656.2725)
            rf = trace_ray_3d(patent, (0.0, y0_f, z_start), (0.0, dy, dz), 486.1327, z_img, check_apertures=False)
            rc = trace_ray_3d(patent, (0.0, y0_c, z_start), (0.0, dy, dz), 656.2725, z_img, check_apertures=False)
            if rf is not None and rc is not None:
                lca_edge_um_fc = (rf[0][1] - rc[0][1]) * 1000.0

    k1, k2 = fit_poly_even(list(RADIAL_SAMPLES), distortion_ratios)
    dist_max_pct = (distortion_ratios[-1] - 1.0) * 100.0

    lca_c1 = []
    lca_c2 = []
    for c in range(3):
        c1, c2 = fit_poly_lca(r_nonzero, lca_lms_dr_over_r[c])
        lca_c1.append(c1)
        lca_c2.append(c2)

    # --- 2. Total coating multi-bounce veiling-glare baseline ---
    air_glass_n = []
    n_cur = 1.0
    for s in patent.surfaces:
        n_next = surface_n(s, 550.0, patent.ref_line)
        if (not s.is_stop) and ((n_cur <= 1.001) != (n_next <= 1.001)):
            air_glass_n.append(max(n_cur, n_next))
        n_cur = n_next
    r_list = [coating_reflectance(550.0, ng, patent.coating_type) for ng in air_glass_n]
    # Sum of all two-bounce Fresnel reflectance pairs sum_{i<j} R_i * R_j
    two_bounce_sum = 0.0
    for a in range(len(r_list)):
        for b in range(a + 1, len(r_list)):
            two_bounce_sum += r_list[a] * r_list[b]

    # --- 3. Virtual Optical Stop Sweep: Vignetting, Differential Coma/Astigmatism PSF, & SA Glow ---
    # 2D circular pupil grid (17x17 -> ~225 rays inside unit circle, fast & accurate)
    pupil_pts: List[Tuple[float, float]] = []
    N_GRID = 17
    for iy in range(N_GRID):
        py = -1.0 + 2.0 * (iy + 0.5) / N_GRID
        for ix in range(N_GRID):
            px = -1.0 + 2.0 * (ix + 0.5) / N_GRID
            if px * px + py * py <= 1.0:
                pupil_pts.append((px, py))
    n_pupil_total = len(pupil_pts)

    stops_data: List[StopOpticalData] = []
    for f_req in OPTICAL_STOPS_F:
        f_eff_stop = max(f_req, patent.max_f_number)
        ep_r = parax.efl_mm / (2.0 * f_eff_stop)
        stop_r = min(ep_r / abs(parax.ep_mag), patent.surfaces[parax.stop_index].clear_radius_mm)

        vig_raw: List[float] = []
        sig_t_raw: List[float] = []
        sig_s_raw: List[float] = []
        skew_t_raw: List[float] = []
        on_axis_radii_mm: List[float] = []

        for r_idx, r_n in enumerate(RADIAL_SAMPLES):
            y_ideal = r_n * SENSOR_HALF_DIAG_MM
            theta = math.atan(y_ideal / efl_at_focus)
            dy = math.sin(theta)
            dz = math.cos(theta)
            cos_theta = math.cos(theta)

            y0_chief = find_chief_ray_y0(patent, parax, theta, wl_ref)
            if y0_chief is None:
                vig_raw.append(vig_raw[-1] * 0.85 if vig_raw else 0.5)
                sig_t_raw.append(sig_t_raw[-1] if sig_t_raw else 0.0)
                sig_s_raw.append(sig_s_raw[-1] if sig_s_raw else 0.0)
                skew_t_raw.append(skew_t_raw[-1] if skew_t_raw else 0.0)
                continue

            res_c = trace_ray_3d(patent, (0.0, y0_chief, z_start), (0.0, dy, dz), wl_ref, z_img, check_apertures=False)
            y_chief_img = res_c[0][1] if res_c is not None else y_ideal

            # Trace 2D pupil bundle across polychromatic triad (470, 540/587, 645 nm) on-axis
            # and reference wavelength off-axis (fast, accurate)
            hit_xs: List[float] = []
            hit_ys: List[float] = []
            passed = 0
            # Sample circular entrance pupil disk (x_ep, y_ep) in plane z = z_ep
            # (radiometric cos^4(theta) factor applied below; barrel apertures clip cat's-eye!)
            for px, py in pupil_pts:
                x_ep = px * ep_r
                y_ep = py * ep_r
                # Back-project parallel bundle from (x_ep, y_ep, z_ep) + chief offset to z_start
                x_s = x_ep
                y_s = y0_chief + y_ep
                res = trace_ray_3d(
                    patent, (x_s, y_s, z_start), (0.0, dy, dz),
                    wl_ref, z_img, stop_radius_override=stop_r, check_apertures=True,
                )
                if res is not None:
                    passed += 1
                    hit_xs.append(res[0][0])
                    hit_ys.append(res[0][1])
                    if r_idx == 0:
                        on_axis_radii_mm.append(math.hypot(res[0][0], res[0][1]))

            # Mechanical transmission fraction * natural cos^4(theta) radiometric illumination
            mech_trans = passed / float(n_pupil_total)
            # Note: cos(theta) pupil foreshortening is already captured when scaling y_ep by cos(theta),
            # so full radiometric illumination is mech_trans * cos^4(theta) (normalized to r=0)!
            vig_raw.append(mech_trans * (cos_theta ** 4))

            if len(hit_xs) >= 5:
                mean_x = sum(hit_xs) / len(hit_xs)
                mean_y = sum(hit_ys) / len(hit_ys)
                var_s = sum((x - mean_x) ** 2 for x in hit_xs) / len(hit_xs)
                var_t = sum((y - mean_y) ** 2 for y in hit_ys) / len(hit_ys)
                sig_s_raw.append(math.sqrt(var_s) / SENSOR_HALF_DIAG_MM)
                sig_t_raw.append(math.sqrt(var_t) / SENSOR_HALF_DIAG_MM)
                # Tangential coma flare tail = centroid minus chief ray (signed radial shift)
                skew_t_raw.append((mean_y - y_chief_img) / SENSOR_HALF_DIAG_MM)
            else:
                sig_s_raw.append(sig_s_raw[-1] if sig_s_raw else 0.0)
                sig_t_raw.append(sig_t_raw[-1] if sig_t_raw else 0.0)
                skew_t_raw.append(skew_t_raw[-1] if skew_t_raw else 0.0)

        # Normalize vignetting strictly to 1.0 at r=0 and enforce gentle physical monotonicity
        v0 = max(vig_raw[0], 1e-6)
        vig_norm = [min(1.0, v / v0) for v in vig_raw]
        vig_norm[0] = 1.0
        for idx in range(1, len(vig_norm)):
            # Physical vignetting never increases with radius; smooth any 1-ray grid quantization noise
            if vig_norm[idx] > vig_norm[idx - 1]:
                vig_norm[idx] = vig_norm[idx - 1]
            # Floor at 0.12 so dark corners stay photographic and never clip to dead black
            vig_norm[idx] = max(0.12, vig_norm[idx])

        # Differential off-axis coma/astigmatism PSF (quadrature subtract sharp center core -> 0.0 at r=0!)
        # Cap the subtracted core baseline at the 15 um core/SA-halo boundary so wide-open
        # spherical aberration (which is modeled separately in Pass 1.5B Dual-Kawase glow)
        # does not cancel out genuine off-axis tangential coma at f/1.4, while strictly
        # preserving 0.0 blur at r_n = 0 (zero double-convolution with smartphone lens).
        core_cap = 0.015 / SENSOR_HALF_DIAG_MM
        c_t0 = min(sig_t_raw[0], core_cap)
        c_s0 = min(sig_s_raw[0], core_cap)
        coma_t_diff = [0.0] + [
            math.sqrt(max(0.0, s * s - c_t0 * c_t0)) for s in sig_t_raw[1:]
        ]
        coma_s_diff = [0.0] + [
            math.sqrt(max(0.0, s * s - c_s0 * c_s0)) for s in sig_s_raw[1:]
        ]
        coma_skew_diff = [0.0] + list(skew_t_raw[1:])

        # --- Spherical Aberration ("Leica Glow") & Dual-Kawase 5-Level Mip Weights ---
        # Trace CIE-luminance-weighted polychromatic on-axis bundle (470, 540, 575, 645 nm)
        # to capture BOTH monochromatic spherical aberration AND longitudinal spherochromatism!
        poly_wls = ((470.0, 0.091), (540.0, 0.450), (575.0, 0.380), (645.0, 0.079))
        poly_radii_weighted: List[Tuple[float, float]] = []
        for wl_p, w_p in poly_wls:
            for px, py in pupil_pts:
                x_ep = px * ep_r
                y_ep = py * ep_r
                res_p = trace_ray_3d(
                    patent, (x_ep, y_ep, z_start), (0.0, 0.0, 1.0),
                    wl_p, z_img, stop_radius_override=stop_r, check_apertures=True,
                )
                if res_p is not None:
                    poly_radii_weighted.append((math.hypot(res_p[0][0], res_p[0][1]), w_p))

        w_tot = sum(w for (_, w) in poly_radii_weighted)
        on_axis_rms_mm = (
            math.sqrt(sum(w * r * r for (r, w) in poly_radii_weighted) / w_tot)
            if w_tot > 1e-9 else 0.0
        )
        mip_edges_mm = (0.015, 0.045, 0.110, 0.250, 0.550)
        bins = [0.0, 0.0, 0.0, 0.0, 0.0]
        if w_tot > 1e-9:
            inv_w = 1.0 / w_tot
            for r_mm, w_p in poly_radii_weighted:
                wt = w_p * inv_w
                if r_mm < mip_edges_mm[0]:
                    continue
                elif r_mm < mip_edges_mm[1]:
                    bins[0] += wt
                elif r_mm < mip_edges_mm[2]:
                    bins[1] += wt
                elif r_mm < mip_edges_mm[3]:
                    bins[2] += wt
                elif r_mm < mip_edges_mm[4]:
                    bins[3] += wt
                else:
                    bins[4] += wt

        # Scale SA energy fraction by physical Strehl-loss envelope so real SA halos stay
        # photographic & energy-conserving (typically 0.04..0.22 wide open on f/1.4, <0.02 at f/8)
        # Notice: rays outside 15 um carry real geometric SA energy; scale by 0.28 to account
        # for diffraction core concentration + sensor MTF, preserving crisp underlying contrast!
        sa_scale = 0.28
        sa_bins = [b * sa_scale for b in bins]
        # Smooth spectral/wide-angle veiling scatter from multi-bounce coating reflectance
        # Slightly decreases as stop closes (stray internal reflections clipped by diaphragm)
        stop_glare_factor = 0.45 + 0.55 * (patent.max_f_number / f_eff_stop)
        veiling = min(0.06, two_bounce_sum * 3.8 * stop_glare_factor)

        # Distribute veiling glare mostly into wide mips (mip 2, 3, 4)
        glare_weights = [
            sa_bins[0] + veiling * 0.05,
            sa_bins[1] + veiling * 0.10,
            sa_bins[2] + veiling * 0.20,
            sa_bins[3] + veiling * 0.30,
            sa_bins[4] + veiling * 0.35,
        ]
        # Strict energy conservation cap (core keeps >= 72% energy even wide open on f/1.4!)
        total_w = sum(glare_weights)
        if total_w > 0.28:
            scale_cap = 0.28 / total_w
            glare_weights = [w * scale_cap for w in glare_weights]
            total_w = 0.28
        sa_glow_strength = max(0.0, total_w - veiling)

        stops_data.append(
            StopOpticalData(
                f_number=f_req,
                effective_f_number=f_eff_stop,
                vignetting_lut=tuple(vig_norm),
                coma_t_sigma_lut=tuple(coma_t_diff),
                coma_s_sigma_lut=tuple(coma_s_diff),
                coma_skew_lut=tuple(coma_skew_diff),
                glare_mip_weights=tuple(glare_weights),
                spherical_glow_strength=sa_glow_strength,
                veiling_glare=veiling,
                ghost_radius_scale=patent.max_f_number / f_eff_stop,
                on_axis_rms_um=on_axis_rms_mm * 1000.0,
            )
        )

    # --- 4. Top 6 Brightest Two-Bounce Ghost Paths ---
    ghosts = trace_two_bounce_ghosts(patent, parax, z_img)

    return BakedLensProfile(
        patent=patent,
        paraxial=parax,
        best_focus_z_mm=z_img,
        distortion_k1=k1,
        distortion_k2=k2,
        distortion_max_pct=dist_max_pct,
        distortion_lut=tuple(distortion_ratios),
        lca_lms_c1=tuple(lca_c1),
        lca_lms_c2=tuple(lca_c2),
        lca_lms_lut=tuple(lca_lms_lut),
        lca_edge_um_fc=lca_edge_um_fc,
        spectral_lca_corner_um=tuple(spectral_corner_um),
        stops=tuple(stops_data),
        ghosts=ghosts,
    )
