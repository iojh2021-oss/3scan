# 3Scan

Lightweight, offline-first Android room scanning and phone-position prototype.

## Current milestone

This first Android foundation includes:

- Kotlin Android application (min SDK 24).
- ARCore optional integration and runtime support checks.
- Camera permission and ARCore install flow.
- Live ARCore camera pose (position and tracking state).
- A lightweight OpenGL ES wireframe room preview with a phone-position marker.
- GitHub Actions debug APK build.

**Important:** this milestone proves device tracking and the rendering pipeline. It does not yet claim to reconstruct accurate room walls or dimensions. Surface/plane collection, room-boundary fitting, compact RT3D export, and relocalization are the next implementation milestones.

## Build

Open this repository in Android Studio, allow Gradle sync, then run the `app` configuration on an ARCore-supported Android device.

Or run the GitHub Actions workflow **Android Debug APK**. It builds `app/build/outputs/apk/debug/app-debug.apk` and uploads it as an artifact.

## Architecture

- `MainActivity`: permissions, ARCore lifecycle, status and controls.
- `RoomWireframeRenderer`: OpenGL ES wireframe renderer and ARCore pose sampling.
- ARCore is declared **optional** so the app can start and report unsupported devices rather than being hidden from them.
- No room photographs or video are written to storage. The current milestone only reads camera frames for on-device tracking.

## Requirements

- Android 7.0 / API 24 or newer.
- Rear camera.
- Google Play Services for AR on supported devices.
- Camera permission.

ARCore support varies by device. The app checks support at runtime and reports the result.

## Roadmap

1. Device diagnostics and live pose tracking.
2. Collect ARCore horizontal/vertical planes and feature points.
3. Fit room floor, walls, corners and dimensions.
4. Save compact geometry and visual landmarks in the `.rt3d` format.
5. Reload a room and relocalize the phone against its saved landmarks.
6. Add accuracy diagnostics and low-power rendering options.
