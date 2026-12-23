# Third-Party Notices — AgX Darkroom

AgX Darkroom is licensed under the **GNU General Public License v3.0 (GPL-3.0)**.  
This file documents all third-party open-source vector icon assets bundled in `android/app/src/main/res/drawable/ic_agx_*.xml`, including their exact upstream origin, pinned version, SPDX license identifier, copyright notice, and verbatim license text.

> **Provenance & Clean-Room Note:** Community repositories redistributing icons extracted from proprietary Samsung APKs (such as `OneUIProject/oneui-icons`) were explicitly rejected during license auditing. All bundled UI icons below are sourced exclusively from **Tabler Icons** (`MIT`, GPL-3.0 compatible), authored cleanly as open-source 24×24 rounded-stroke vectors, and adapted only in stroke weight (`1.75dp`) and Android `VectorDrawable` XML formatting to harmonize with Samsung One UI 6/7 proportions.

---

## 1. Tabler Icons (`v3.60.0`)

- **Project:** Tabler Icons
- **Upstream Repository:** https://github.com/tabler/tabler-icons
- **Pinned Release:** [`v3.60.0`](https://github.com/tabler/tabler-icons/releases/tag/v3.60.0) (2026-12-18)
- **License File:** https://github.com/tabler/tabler-icons/blob/v3.60.0/LICENSE
- **SPDX License Identifier:** `MIT`
- **Copyright:** `Copyright (c) 2020-2026 Paweł Kuna`
- **Modifications Made:** Converted upstream 24×24 outline SVG paths (`icons/outline/*.svg`) into Android `VectorDrawable` XML files (`24dp` viewport, `android:strokeWidth="1.75"`, `android:strokeColor="#FFFFFF"`, `android:strokeLineCap="round"`, `android:strokeLineJoin="round"`). No proprietary assets added.

### Per-Icon Attribution Manifest (36 Icons)

| # | Screen / Group | Android Drawable File | Upstream Tabler Icon | Upstream Pinned URL | SPDX | Copyright |
| :-: | :--- | :--- | :--- | :--- | :-: | :--- |
| 1 | Camera | `android/app/src/main/res/drawable/ic_agx_flip_camera.xml` | `camera-rotate` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/camera-rotate.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 2 | Camera | `android/app/src/main/res/drawable/ic_agx_manual_controls.xml` | `adjustments-horizontal` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/adjustments-horizontal.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 3 | Camera | `android/app/src/main/res/drawable/ic_agx_focus_peaking.xml` | `focus-2` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/focus-2.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 4 | Camera | `android/app/src/main/res/drawable/ic_agx_grid.xml` | `grid-3x3` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/grid-3x3.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 5 | Camera | `android/app/src/main/res/drawable/ic_agx_exposure.xml` | `exposure` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/exposure.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 6 | Camera | `android/app/src/main/res/drawable/ic_agx_timer.xml` | `stopwatch` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/stopwatch.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 7 | Film Roll | `android/app/src/main/res/drawable/ic_agx_film_roll.xml` | `movie` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/movie.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 8 | Film Roll | `android/app/src/main/res/drawable/ic_agx_negative_toggle.xml` | `contrast` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/contrast.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 9 | Film Roll | `android/app/src/main/res/drawable/ic_agx_quick_save.xml` | `download` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/download.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 10 | Film Roll | `android/app/src/main/res/drawable/ic_agx_develop_mc.xml` | `flask` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/flask.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 11 | Film Roll | `android/app/src/main/res/drawable/ic_agx_share.xml` | `share` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/share.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 12 | Film Roll | `android/app/src/main/res/drawable/ic_agx_edit.xml` | `pencil` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/pencil.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 13 | Film Roll | `android/app/src/main/res/drawable/ic_agx_pin.xml` | `pin` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/pin.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 14 | Film Roll | `android/app/src/main/res/drawable/ic_agx_delete.xml` | `trash` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/trash.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 15 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_back.xml` | `chevron-left` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/chevron-left.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 16 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_split.xml` | `separator-vertical` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/separator-vertical.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 17 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_xray.xml` | `scan-eye` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/scan-eye.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 18 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_export.xml` | `photo-down` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/photo-down.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 19 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_stocks.xml` | `color-swatch` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/color-swatch.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 20 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_light.xml` | `sun` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/sun.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 21 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_color.xml` | `color-filter` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/color-filter.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 22 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_optics_lens.xml` | `lens-convex` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/lens-convex.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 23 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_aperture_stop.xml` | `aperture` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/aperture.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 24 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_physics.xml` | `atom` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/atom.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 25 | Darkroom Top/Bottom | `android/app/src/main/res/drawable/ic_agx_microscope.xml` | `microscope` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/microscope.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 26 | 3D Grain Microscope | `android/app/src/main/res/drawable/ic_agx_cube_3d.xml` | `cube` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/cube.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 27 | 3D Grain Microscope | `android/app/src/main/res/drawable/ic_agx_view_top.xml` | `box-model-2` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/box-model-2.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 28 | 3D Grain Microscope | `android/app/src/main/res/drawable/ic_agx_view_side.xml` | `layout-distribute-horizontal` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/layout-distribute-horizontal.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 29 | 3D Grain Microscope | `android/app/src/main/res/drawable/ic_agx_orbit.xml` | `view-360-arrow` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/view-360-arrow.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 30 | 3D Grain Microscope | `android/app/src/main/res/drawable/ic_agx_layers.xml` | `stack-2` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/stack-2.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 31 | 3D Grain Microscope | `android/app/src/main/res/drawable/ic_agx_zoom_in.xml` | `zoom-in` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/zoom-in.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 32 | 3D Grain Microscope | `android/app/src/main/res/drawable/ic_agx_zoom_out.xml` | `zoom-out` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/zoom-out.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 33 | Camera | `android/app/src/main/res/drawable/ic_agx_flash_off.xml` | `bolt-off` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/bolt-off.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 34 | Camera | `android/app/src/main/res/drawable/ic_agx_flash_on.xml` | `bolt` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/bolt.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 35 | Camera | `android/app/src/main/res/drawable/ic_agx_flash_auto.xml` | `bolt` (adapted with `A` indicator) | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/bolt.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |
| 36 | Film Roll / Darkroom | `android/app/src/main/res/drawable/ic_agx_more_vert.xml` | `dots-vertical` | https://github.com/tabler/tabler-icons/blob/v3.60.0/icons/outline/dots-vertical.svg | `MIT` | Copyright (c) 2020-2026 Paweł Kuna |

---

### Verbatim MIT License Text (Tabler Icons)

```text
MIT License

Copyright (c) 2020-2026 Paweł Kuna

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
