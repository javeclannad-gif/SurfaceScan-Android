# SurfaceScan Android — Hybrid Vision

SurfaceScan is an offline-first Android surface-inspection prototype. The hybrid pipeline combines an ONNX detector with classical OpenCV image analysis and deterministic inspection guidance.

## Hybrid architecture

1. **CameraX capture** supplies live frames and high-resolution photographs.
2. **Image-quality analysis** checks approximate brightness and sharpness and reports capture warnings.
3. **ONNX inference** identifies learned candidate patterns using the bundled `SurfaceScan.onnx` model.
4. **Classical OpenCV analysis** uses grayscale conversion, CLAHE, blur reduction, Canny edges, morphology and contour geometry to identify crack-like line candidates.
5. **Evidence fusion** marks spatially overlapping AI and classical candidates as corroborated while retaining disagreements.
6. **Inspection reporting** summarizes candidate evidence and limitations. The optional LiteRT-LM assistant remains a text-only report explainer; it does not inspect images.

All image analysis runs locally. No image upload or runtime model download is required.

## Current classical-analysis scope

The first classical analyzer is intentionally limited to **crack-like line candidates**. It is not a general defect classifier. Its geometric score is a ranking heuristic, not a probability. Shadows, grout lines, scratches, seams, textures and reflections can produce false positives. The analyzer must be tuned and evaluated using labelled images before it is treated as dependable.

The image-quality checks are advisory and do not prevent a scan. Low light, very bright exposure or possible blur can reduce the usefulness of either analysis branch.

## Build

The GitHub Actions workflow builds a debug APK with Java 17, Android SDK 35 and Gradle 8.9. It runs for pushes to `main`, pull requests targeting `main`, and manual workflow dispatches.

1. Open the Actions tab.
2. Select **Build SurfaceScan Android APK**.
3. Open a successful run.
4. Download the `SurfaceScan-debug-apk` artifact.

## Model requirements still to verify

The ONNX decoder currently assumes YOLO-style output shaped `[1,9,8400]` or `[1,8400,9]`, with four box values and five class scores. It currently stretches images to 640 × 640. Confirm the actual model input/output names, tensor shapes, class order, normalization and resize/letterbox behavior before relying on detections.

Preview crop, rotation and overlay coordinate mapping also require device validation. The current hybrid branch does not claim to have solved these remaining geometry/model-contract issues.

## Validation status

A successful CI build verifies compilation and packaging only. It does not establish detection accuracy or safety. Test with labelled photos containing cracks and hard negatives such as grout, shadows, scratches and textured flooring. Track precision, recall, false positives, missed findings, latency and memory use on the TECNO POVA 7.

SurfaceScan reports **possible findings**, not confirmed defects or structural safety assessments. A phone image cannot establish hidden moisture, confirm mold, or certify structural integrity. Keep clear of unstable or hazardous areas and seek qualified assessment for structural cracks, active leaks, electrical hazards or extensive suspected mold.

## Offline language assistant

The existing local assistant is optional and receives the text inspection summary only. The vision pipeline works without importing a language model. Check free storage and device performance before choosing to install a large optional language model.
