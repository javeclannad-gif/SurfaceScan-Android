# SurfaceScan Android ONNX Integration Starter

This starter app bundles the uploaded `best.onnx` model in `app/src/main/assets/SurfaceScan.onnx` and includes CameraX preview/analyzer, a simple YUV-to-RGB conversion, ONNX Runtime inference, a YOLO-style output decoder, class-wise NMS, and overlay rendering.

## Build
Open the folder in Android Studio (Giraffe or newer), allow Gradle sync, then build/run on an Android device with camera permission.

## Important limitations — not yet device-verified
- No Gradle wrapper included and this environment did not have Android SDK/build tools or Gradle to compile/test it.
- ONNX output tensor dimensions and numerical behavior could not be independently inspected with ONNX tools here. The decoder assumes common YOLO11 exported output `[1, 9, 8400]` or `[1, 8400, 9]`, with 4 box coordinates followed by 5 class scores, no objectness term. If the actual tensor differs, decoder adjustment is required.
- Input preprocessing presently stretches frames to 640x640 rather than letterboxing; box scaling/preview alignment is approximate and requires calibration.
- This is an integration starter, not a validated app. No detection accuracy, speed, Android compatibility, or APK build result is claimed.
- For production, add frame rotation handling, proper letterbox preprocessing and inverse mapping, model tensor inspection, configurable thresholds, diagnostics, lifecycle hardening and performance profiling.
