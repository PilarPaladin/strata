# Privacy Policy

**Strata** is built to be completely private by design.

- **Zero Data Collection:** Strata collects, stores, and transmits **zero** personal data, analytics, or telemetry to any server. In fact, `AndroidManifest.xml` does not even request the `INTERNET` permission—Strata is physically incapable of sending data over the network—and `android:allowBackup="false"` keeps your private Film Roll negatives out of cloud backups. If an unexpected crash occurs, diagnostic details are written strictly to local on-device app storage so you can inspect or copy them yourself; nothing is ever uploaded.
- **100% On-Device Processing:** Every Camera2 RAW capture, Vulkan 1.1+ film emulsion simulation, 3D Grain Microscope view, and Display P3 JPEG / HEIC / sRGB JPEG export runs strictly locally on your phone.
- **Permissions Used:** Strata requests only a single Android permission in `AndroidManifest.xml`:
  - **Camera (`android.permission.CAMERA`):** Used strictly for the live viewfinder and capturing linear RAW negatives into your local Film Roll.
  - Importing external `.dng` files uses Android's system file picker and saving exports uses Android's MediaStore—no broad storage or gallery permissions are requested.
- **License & Warranty:** Strata is free, open-source software licensed under the **GNU General Public License v3.0** ([`LICENSE`](LICENSE)). It is provided **"as is"**, without warranty of any kind, express or implied.
- **Contact:** Have a question or privacy concern? Open an issue on GitHub at [github.com/PilarPaladin/strata/issues](https://github.com/PilarPaladin/strata/issues).
