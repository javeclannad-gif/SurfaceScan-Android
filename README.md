# SurfaceScan Android

SurfaceScan is an Android surface-inspection prototype using CameraX for the live camera feed and ONNX Runtime for on-device inference.

## Current app features

- Live rear-camera preview and frame analysis.
- ONNX model loaded from `app/src/main/assets/SurfaceScan.onnx`.
- Offline inference after the model is loaded.
- Detection-box overlay and candidate count.
- Pause/resume scanning and flashlight control (when the device supports a flash unit).
- Dark inspection interface with a live status indicator.
- Full inspection sessions aggregate candidate detections across analyzed camera frames.
- **Finish Scan & Get AI Guide** sends the aggregated inspection report to the on-device LiteRT-LM assistant.
- The local assistant automatically generates a post-scan guide covering candidate findings, uncertainty, and safe next steps, then supports follow-up questions.
- The ONNX vision model analyzes pixels; the language model receives the text report and does not independently inspect images.
- Users still need to import a compatible `.litertlm` model into app-private storage before the written guide can be generated.

## Build

The GitHub Actions workflow builds a debug APK with Java 17, Android SDK 35, and Gradle 8.9. It runs for pushes to `main`, pull requests targeting `main`, and manual workflow dispatches.

1. Open the Actions tab.
2. Select **Build SurfaceScan Android APK**.
3. Open a successful run.
4. Download the `SurfaceScan-debug-apk` artifact.

The workflow installs Gradle directly, so a Gradle wrapper is not currently required for CI.

## Offline language model setup

The APK build downloads a pinned 614 MB Qwen3-0.6B LiteRT model and verifies its SHA-256 before packaging it inside the app. On first use, SurfaceScan copies the bundled model into private app storage and verifies it again; users do not need to download or import a model themselves. Keep at least 700 MB of free app storage for first-time setup. The bundled model uses the Apache-2.0-licensed LiteRT Community Qwen3-0.6B artifact. The ONNX vision detector is the image-scanning component; the language model only interprets the aggregated text findings and writes the post-scan guide. The initial target model is [Qwen3-0.6B from LiteRT Community](https://huggingface.co/litert-community/Qwen3-0.6B), using the `Qwen3-0.6B.litertlm` dynamic INT8 artifact (about 586 MiB / 614 MB download). Download the exact file from [this model file page](https://huggingface.co/litert-community/Qwen3-0.6B/blob/main/Qwen3-0.6B.litertlm), then finish a scan and tap **Finish Scan & Get AI Guide**. The included model initializes automatically. The file SHA-256 published by the model host is `c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108`. The model is copied to app-private storage; no network permission or model download is required at runtime; the model is bundled during the APK build. The first version uses the CPU backend for broad compatibility. Performance, memory use, and model compatibility must be measured on the TECNO POVA 7 before calling the assistant production-ready. Check free storage before importing.

## Important validation notes

This repository is an integration prototype, not a validated inspection instrument.

- The current decoder assumes YOLO-style output shaped `[1,9,8400]` or `[1,8400,9]`, with four box values and five class scores. Confirm the actual ONNX input/output names, shapes, class order, and preprocessing before relying on detections.
- Input frames are resized directly to 640 × 640. This is not letterbox preprocessing, and overlay alignment can be approximate.
- Camera rotation and preview crop alignment need device testing.
- The app's displayed detections are model candidates, not verified structural diagnoses. Confirm findings with an appropriate inspection process.
- A successful CI build confirms compilation and artifact packaging only; it does not validate detection accuracy, inference speed, or compatibility with every Android device.

## Next engineering checks

1. Inspect the ONNX graph and confirm input/output tensor metadata.
2. Implement model-specific preprocessing and output decoding.
3. Correct coordinate mapping for image rotation and PreviewView scale type.
4. Add representative test images and evaluate precision, recall, and false positives.
5. Profile inference latency and memory use on target phones.
6. Validate that the full-session aggregation and automatic guide generation work on the TECNO POVA 7 after importing the local model.
