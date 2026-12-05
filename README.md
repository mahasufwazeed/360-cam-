# 360° Photo Camera (Android Native + OpenCV)

Modular native Android 360° spherical photo capture and on-device stitching application.

## Architecture
* `sensor/SensorFusionEngine.kt` — `TYPE_ROTATION_VECTOR` + `TYPE_GYROSCOPE` + `TYPE_ACCELEROMETER` fusion with stability gating.
* `camera/CameraEngine.kt` — CameraX `Preview` + `ImageCapture`, Camera2 intrinsic FOV calculation, and AE/AWB locking.
* `capture/CaptureSessionController.kt` — Dynamic ~30% overlap spherical grid, 600ms hold-to-capture, duplicate prevention, quality check, per-tile retake, and pause/resume JSON manifest persistence.
* `cpp/stitcher_jni.cpp` & `stitching/OpenCVStitchingEngine.kt` — OpenCV `SphericalWarper`, ORB feature matching, `BundleAdjusterRay`, `GainCompensator`, `GraphCutSeamFinder`, `MultiBandBlender`, 2:1 equirectangular export, and GPano XMP metadata.
* `ui/` — Jetpack Compose `CaptureScreen`, `StitchingScreen`, and `Viewer360Screen` (with MediaStore Save and `FileProvider` Share).

## Setup & Build (Android Studio)
1. Download the **OpenCV Android SDK** (4.x) and extract it.
2. In `local.properties` (or `app/build.gradle.kts` `cmake.arguments`), set:
   ```properties
   sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
   ```
   and pass `-DOpenCV_DIR=C:/path/to/OpenCV-android-sdk/sdk/native/jni` in `app/build.gradle.kts` `externalNativeBuild.cmake.arguments`.
3. Open `photo360-android` in **Android Studio**, sync Gradle, and deploy to a **physical Android device** with Camera + Gyroscope + Accelerometer.

## Phase 5 Hardware Testing Checklist (Run on Physical Device)
- [ ] Verify dynamic FOV grid covers 360° horizontal × 180° vertical.
- [ ] Verify AE/AWB locks after first tile and minimizes exposure seams.
- [ ] Verify per-tile retake and pause/resume manifest recovery.
- [ ] Verify OpenCV stitching output is 2:1 equirectangular (`4096x2048`) with GPano XMP tags.
- [ ] Verify saved JPEG opens as a 360° photosphere in Google Photos / 360° viewers.
