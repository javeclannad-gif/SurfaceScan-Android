# SurfaceScan Android

SurfaceScan is an offline-first Android surface-inspection prototype. CameraX captures images, a bundled ONNX model proposes trained defect categories, and a lightweight classical image-analysis fallback flags additional visual irregularities.

## Current implementation

- Live rear-camera preview and camera-frame analysis.
- Bundled `app/src/main/assets/SurfaceScan.onnx` vision model; no manual ONNX import is required.
- Basic image-analysis fallback continues to run if the ONNX model is unavailable or an inference call fails.
- Hybrid candidate merging with overlap suppression.
- Letterbox preprocessing and inverse coordinate mapping for ONNX detections.
- Detection overlay, candidate count, pause/resume, flashlight control, photo capture, and inspection report.
- Reports distinguish trained-model candidates from basic visual clues.
- Dark midnight-blue, cobalt, and cyan-inspired styling with serif typography aligned with OMNIA.
- No account, network service, or cloud upload is required for the current scanning path.

## Build

GitHub Actions builds a debug APK using Java 17, Android SDK 35, and Gradle 8.9.

1. Open the Actions tab.
2. Select **Build SurfaceScan Android APK**.
3. Open a successful run.
4. Download the `SurfaceScan-debug-apk` artifact.

## Detection limitations

SurfaceScan is a visual-assistance prototype, not a certified inspection instrument.

- The bundled ONNX decoder currently expects a YOLO-style output with four box values and five class scores, in either `[1, 9, 8400]` or `[1, 8400, 9]` layout. Model metadata and class ordering must match this assumption.
- The trained model's five labels are crack, water damage, material loss, corrosion, and bulging. It does not have a dedicated mold/mildew class.
- The basic fallback detects contrast, texture, and line-like patterns. It cannot identify the physical cause of those patterns and may produce false positives.
- Model scores and visual-indicator scores are not calibrated probabilities.
- A result with no candidates does not establish that a surface is defect-free or safe.
- Preview crop and camera rotation alignment still need device-level validation.
- No automatic mold diagnosis, structural certification, or professional building assessment is provided.

## Quality and validation

A successful CI build checks compilation and packaging, not detection accuracy. Before relying on the app, test representative images of cracks, damp staining, peeling/coating loss, corrosion, clean surfaces, textured materials, shadows, and varied lighting. Track false positives and missed detections separately. Any future model update should include its training class map, input/output metadata, preprocessing contract, and evaluation results.

## Product direction

The goal is a simple workflow: point the camera at a surface, capture a photo, review understandable candidate findings, and receive cautious next steps. The interface should never make users import a vision model manually or imply that automated results replace a qualified inspection.
