# 3scan

Android app: live 3D scan with ARCore (grayscale, compact point cloud), top-down radar minimap,
first-person / free-look 3D view, PLY export and a built-in diagnostics report.

- Build: push to `main` → GitHub Actions builds the APK and publishes it as release `latest` (3scan.apk).
- Output files go to `Download/3scan/` (scan_*.ply and report_*.txt).
- Needs an ARCore-supported phone with Depth support.

## Modes
- **AR scan** (needs ARCore + Depth): live point cloud, radar, PLY export.
- **Sonar ruler** (any phone with speaker + mic): chirp echo ranging to the nearest wall, calibration, sensor/microphone inventory.
