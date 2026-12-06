# Motion, ball detection and swing verification

Three pieces of code answer different questions about a recording. The normal post-stop Android workflow uses **motion** to propose *when something happened*. The lab uses a **ball detector** to locate the ball and compare its state around a candidate. The **Swing Verifier** asks whether ten face-on frames of that candidate show a golf swing. A practice swing is a positive example for the verifier. [Post-stop workflow](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/PostStopSwingWorkflow.kt) · [Ball-state logic](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/BallStateValidation.kt) · [Verifier model](../GolfCam_Android_MVP/tools/swing_verifier/verifier_model.py)

## Motion candidates

Android decodes sampled luminance frames, scores changes over time, smooths the scores and merges nearby regions above threshold. Ordinary setup movement can generate candidates. The root lab export contains 20 analyses, 40 human candidate decisions and three missed-swing records. These are review records with different units and do not yield a stand-alone end-to-end accuracy percentage. The Pi has a separate post-recording analysis CLI. [Android detector](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/MotionSwingDetector.kt) · [Pi implementation](../camera/src/swing_detection/) · [Motion lab export](../swing-detection-dataset.json)

## Golf-ball detection

The private Roboflow export used for the ball experiment contains 24 training images and 22 validation images, each with one labelled ball box. The local run settings specify YOLOv8n, a 640-pixel input, batch size 4, seed 42, up to 80 epochs and patience 20. The Android code runs the detector on the full frame, decodes the output and filters detections by their centre relative to the selected region. [Android inference](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/OnnxGolfBallDetector.kt)

| Logged validation row | Box precision | Box recall | mAP50 | mAP50–95 |
| --- | ---: | ---: | ---: | ---: |
| Epoch 44, highest logged mAP50–95 | 0.59029 | 0.77273 | 0.72790 | 0.35610 |
| Epoch 64, last logged epoch | 0.55992 | 0.77273 | 0.63172 | 0.25381 |

These are **bounding-box validation metrics**. mAP50 scores detections at an intersection-over-union threshold of 0.50. mAP50–95 averages over progressively tighter overlap thresholds. The difference matters for a small ball. This experiment provides no independent estimate for deciding whether a player hit the ball during a range session.

**Provenance.** The rows above come from the private `golfball_v1/results.csv` (SHA-256 `b543f36834bfe954e7ccc769d8a23f3a310b776bfda3878300d76bad0cb66017`). Its run's `weights/best.onnx` and the Android asset have identical bytes (SHA-256 `8807d940012264c301ea07e94398596528cd54b535770b1be50f7d6a2cfcf771`). The original settings, CSV and labelled image split are held outside Git. A separate local run used different settings and lacks an artifact match to the app. [Bundled model location](../GolfCam_Android_MVP/app/src/main/assets/) · [Model and data attribution](../ATTRIBUTION.md)

## Swing Verifier

Human review assigned 48 real swings, 19 practice swings, 115 non-swings and four partial swings in the v2 export. Real and practice swings map to `SWING`. The four partials were excluded, leaving 182 candidates with ten ordered face-on frames each. Splitting by `captureGroupId` kept all candidates from a capture group together. The v2 split has 23 training groups and six validation groups, with zero common IDs or byte-identical frames across the two splits. Independence across golfers and venues has not been demonstrated. [Manifest preparation](../GolfCam_Android_MVP/tools/swing_verifier/prepare_manifest.py) · [Integrity report](../GolfCam_Android_MVP/tools/swing_verifier/runs/v2/integrity_report.json)

| Experiment | Validation result | Interpretation |
| --- | --- | --- |
| v1 · 61 train, 10 validation | Mean pooling 9/10. Mean + max pooling 10/10. | Only five positive and five negative validation examples from five groups. |
| v2 · 149 train, 33 validation | Always non-swing 20/33. Motion-score baseline 26/33. Mean pooling 30/33. Mean + max pooling 32/33. | Pooling variants were compared on validation. The selected model missed one practice swing and had no false positives at 0.50. |
| v2 export · same 33 candidates | PyTorch and ONNX agreed on all 33 classes. Maximum absolute probability difference 9.36 × 10⁻⁶. | Checks CPU export fidelity using matching input tensors. |
| Android · five selected fixtures | Physical handset matched the reference tensor hashes and all five classes. Maximum absolute probability difference 1.27 × 10⁻⁶. | Checks preprocessing and inference on that device. The known false negative persisted. |

The frozen backbone encodes each frame independently. Pooling over the ten frame features gives the classifier a description of the candidate as a whole. The v2 training split reached 149/149 for the selected head. The 32/33 score is a model-selection validation result. A prospective evaluation would freeze the threshold, save predictions on new captures, obtain independent human labels and report missed swings as well as misclassified candidates. The release engine factory returns `null`. [v1 run](../GolfCam_Android_MVP/tools/swing_verifier/runs/v1/README.md) · [v2 model, confusion matrix and threshold sweep](../GolfCam_Android_MVP/tools/swing_verifier/runs/v2/README.md) · [Device test record](../GolfCam_Android_MVP/tools/swing_verifier/ANDROID_V2_VALIDATION.md) · [Release source](../GolfCam_Android_MVP/app/src/release/java/com/golfcam/app/data/swing/AndroidSwingVerifierV2.kt)
