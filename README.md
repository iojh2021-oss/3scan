# 3scan

Android app: live 3D scan with ARCore (grayscale, compact point cloud), top-down radar minimap,
first-person / free-look 3D view, PLY export and a built-in diagnostics report.

- Build: push to `main` → GitHub Actions builds the APK and publishes it as release `latest` (3scan.apk).
- Output files go to `Download/3scan/` (scan_*.ply and report_*.txt).
- Needs an ARCore-supported phone with Depth support.

## Modes
- **AR scan** (needs ARCore + Depth): live point cloud, radar, PLY export.
- **Sonar ruler** (any phone with speaker + mic): chirp echo ranging to the nearest wall, calibration, sensor/microphone inventory.

- **Smart depth (no ARCore, no gyroscope)** — made for phones such as the Galaxy A05s (SM-A057F: camera + accelerometer only):
  1. *Geometric ruler*: accelerometer tilt + camera height + lens focal length (Camera2) give the distance to any floor point,
     the distance between two floor points and the height of an object. Live crosshair readout while aiming.
     Typical error 3–10 % (shown on every result); calibrate the camera height from one known floor distance in Settings.
  2. *AI depth*: Depth Anything V2 Small (ONNX Runtime) on a frozen frame → colour depth map, metric scale fitted on the floor pixels
     (so 1 and 2 reinforce each other), 3-D distance between any two points, top-down map and PLY export (`Download/3scan/`).
  - Model file: CI downloads `onnx-community/depth-anything-v2-small` (`model_quantized.onnx`, Apache-2.0) into `assets/models/depth.onnx`;
    if that step fails, pick any Depth-Anything ONNX file inside the app (Settings → choose model). A metric model
    (e.g. a *Metric-Indoor-Small* export) can be selected too (Settings → output type = metric).
  - Limits: single view per frozen frame (no gyroscope → no multi-view tracking); AI depth is an estimate, not a measurement.
  - APK is built for `arm64-v8a` only.
