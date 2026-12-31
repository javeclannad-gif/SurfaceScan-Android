# SurfaceScan Android

SurfaceScan is an offline-first Android surface-screening prototype. CameraX captures live frames and still photos. The current scanner uses deterministic image heuristics to flag visual patterns; it does **not** currently run ONNX inference, even though an ONNX asset is present in the repository.

## Current implementation

- Live rear-camera preview and basic visual-pattern analysis.
- Photo capture and a scrollable inspection report.
- Heuristic candidate categories: crack-like lines, peeling-paint patterns, staining/discoloration, dark clustered spotting, and rough/uneven texture.
- Detection overlay, candidate count, pause/resume, and flashlight control.
- Reports include cautious, category-specific next steps and safety guidance.
- Dark crimson / near-black styling with Android serif typography.
- No account, network service, or cloud upload is required for scanning.

## Important interpretation limits

The labels describe image appearance, not confirmed physical causes:

- A crack-like line is not proof of a structural crack.
- Dark clustered spotting is not a mold diagnosis.
- Staining does not establish water damage without inspection.
- Peeling-paint patterns need an in-person check for the underlying cause.
- Rough texture may be normal material texture.

The heuristic scores are visual-indicator scores, not calibrated probabilities or confidence estimates. Candidate boxes are not validated defect detections. A result with no candidates does not establish that a surface is defect-free or safe. Keep clear of unstable surfaces, active leaks, electrical hazards, and suspected mold or unknown materials; seek qualified assessment when appropriate.

## Research evaluation requirements

The evaluation report must calculate, **per defect class**:

- Precision
- Recall
- F1-score
- Average Precision (AP), then mean Average Precision (mAP) across classes

These are dataset-level evaluation metrics, not values that can be truthfully calculated from a single unlabeled camera scan. They require a held-out, manually labeled ground-truth dataset, a documented class map, a defined IoU matching threshold, and recorded predictions. Do not display fabricated accuracy values. This repository does not currently contain a verified labeled evaluation dataset or a validated metric report, so these research metrics remain outstanding.

## Build

GitHub Actions builds a debug APK using Java 17, Android SDK 35, and Gradle 8.9.

1. Open the Actions tab.
2. Select **Build SurfaceScan Android APK**.
3. Open a successful run.
4. Download the `SurfaceScan-debug-apk` artifact.

A successful CI build checks compilation and packaging only. It does not validate defect-detection accuracy or real-device camera alignment.
