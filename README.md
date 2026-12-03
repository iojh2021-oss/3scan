# 3Scan

Offline-first Android camera scanning prototype with an ARCore-independent CameraX fallback.

## Current camera fallback milestone

- Live rear-camera preview using CameraX.
- On-device luminance-based sparse corner/edge feature detection.
- Live visual feature overlay.
- Rotation-vector sensor readout (yaw, pitch, roll).
- Start, pause, reset and save scan session controls.
- Saves a compact JSON-based `.rt3d` feature-session file in app-private storage.
- Camera frames are processed in memory; no photos or videos are written.

## Important accuracy boundary

On devices without ARCore/Depth support, this fallback is **not yet a metric 3D room scanner**. It records normalized image feature coordinates per frame and phone orientation. It does not currently recover camera translation, depth, wall planes, room dimensions, or a metrically scaled 3D mesh. The overlay marks image features, not reconstructed 3D points.

The next engineering milestone is temporal feature correspondence/visual odometry, followed by multi-view geometry or a supported depth source, plane fitting, room-boundary estimation, and relocalization. Do not interpret the current `.rt3d` feature session as a measured room model.

## Build

GitHub Actions workflow: **Android Debug APK**. It uploads `app-debug.apk` as an artifact.

## Stack

- Kotlin / Android
- CameraX Preview + ImageAnalysis
- Android rotation-vector sensor
- OpenGL ES renderer retained for the ARCore path
- ARCore remains optional and is used only on supported devices

## Privacy

Camera frames are analyzed on-device and discarded after processing. Only extracted feature coordinates, frame dimensions, timestamps, and orientation values are stored when the user explicitly saves a scan.
