# Swing Verifier v2: advisory Android validation

The model and fixture assets, ONNX implementation, and fixture runner are in the
`debug` source set. Release uses a null engine and does not package these assets.
The existing ball detector's ONNX Runtime Android 1.29.0 dependency is reused.
No candidate is selected, filtered, trimmed, or reclassified by the ball model.

## Physical fixture results, 2026-09-05

Passed on **HUAWEI VOG-L29, Android 10 / API 29**. Every original-JPEG tensor and
every lossless oracle tensor matches its full Python reference exactly (all
3,840,000 float32 values across five candidates). The highest probability error
is **1.2672161e-6**, below the mandatory 1e-3 limit. All five predicted classes
match; the known practice-swing false negative remains a false negative.

| Fixture | Python P(SWING) | Android P(SWING) | Absolute difference |
|---|---:|---:|---:|
| Clear REAL_SWING | 0.9994723602 | 0.9994723589 | 1.2573e-9 |
| Clear PRACTICE_SWING | 0.9991361720 | 0.9991361794 | 7.4079e-9 |
| Clear NOT_A_SWING | 0.0004396369 | 0.0004396363 | 6.2863e-10 |
| Borderline NOT_A_SWING | 0.4083217089 | 0.4083204417 | 1.2672e-6 |
| PRACTICE_SWING false negative | 0.1818634722 | 0.1818641817 | 7.0948e-7 |

The instrumentation test also verifies that a missing Face-On source produces
VERIFIER_ERROR with a null probability and never falls back to DTL. The fixture
test took 3.512 seconds in total; this is harness time, not live-candidate latency.
Full device diagnostics: [device_parity_report.json](android_validation/device_parity_report.json).

No prospective range-session accuracy is claimed by these fixture results.

Final checks: **264 JVM tests passed** (11 dedicated v2 tests),
`:app:assembleDebug` passed, `:app:assembleDebugAndroidTest` passed,
`:app:lintDebug` passed (0 errors, 29 warnings, 2 hints), and `git diff --check`
passed. The targeted physical instrumentation test passed. The final debug and
test APKs were installed with `adb install -r`; app data was retained. The frozen
model, checkpoint, existing metrics, manifest, and dataset were not modified.

## Files changed

- `app/build.gradle.kts`: mandatory SHA check before debug builds.
- `app/src/debug/assets/swing_verifier_v2.onnx`: exact frozen model.
- `app/src/debug/assets/verifier_v2_fixtures/`: five sequences, full references,
  JPEGs, compressed decoded RGB data and tensors (106 files).
- `app/src/debug/java/com/golfcam/app/data/swing/AndroidSwingVerifierV2.kt`:
  Android inference, runtime contract checks, parity gate and diagnostics.
- `app/src/release/java/com/golfcam/app/data/swing/AndroidSwingVerifierV2.kt`:
  null engine factory; no verifier implementation or assets in release.
- `app/src/main/java/com/golfcam/app/data/swing/SwingVerifierV2.kt`: pure
  preprocessing, sampling, immutable records, version keys, cohorts/evaluation.
- `app/src/main/java/com/golfcam/app/data/swing/SwingDetectionLab.kt`: prediction
  persistence, chronology, label guard, actions and review state.
- `app/src/main/java/com/golfcam/app/data/swing/AndroidSwingDetectionLabStorage.kt`:
  persisted evaluation report.
- `app/src/main/java/com/golfcam/app/data/swing/SwingVerifierDataset.kt` and
  `AndroidSwingVerifierDatasetExporter.kt`: shared existing sampling/frame
  preparation, with export behavior preserved.
- `app/src/main/java/com/golfcam/app/MainActivity.kt`, `MainViewModel.kt`,
  `ui/GolfCamApp.kt`, `ui/screens/SettingsScreen.kt`, and
  `ui/screens/SwingDetectionLabSection.kt`: debug action wiring and advisory UI.
- `app/src/test/java/com/golfcam/app/data/swing/SwingVerifierV2Test.kt` and
  `app/src/androidTest/java/com/golfcam/app/data/swing/SwingVerifierV2DeviceTest.kt`:
  JVM and physical-device checks.
- `tools/swing_verifier/make_android_fixtures.py`, this guide, and
  `tools/swing_verifier/android_validation/`: reproducible fixtures and evidence.

## Model and preprocessing contract

Asset: `app/src/debug/assets/swing_verifier_v2.onnx`. Build task
`verifySwingVerifierV2Asset` and runtime initialization require SHA-256:
`f99d9474808eed90312c8a5eda52e173a58e37f1ce17e6bbb5a1802e7ed1b2fb`.

Exactly one float32 input `frames`, fixed `[1,10,3,160,160]`, and one float32
output `swing_logit`, fixed `[1]`, are required. Other names/types/shapes fail.
Apply sigmoid once; SWING when P(SWING) >= 0.50. This threshold is fixed.

Sampling uses the same shared `inclusiveSwingVerifierTimes` function as the
dataset exporter: `first=max(0,start-0.3)`, `last=min(duration,end+0.5)`,
`time[i]=first+((last-first)/9)*i`, for i=0..9. Bounds are also clamped when
candidates lie outside the source. Use the analysis track duration (microsecond
precision), and request `OPTION_CLOSEST` at `roundToLong(time * 1_000_000)`.
Only the Face-On path is read. No DTL fallback occurs.

The existing export preparation is shared without changing its behavior: apply
video metadata rotation, scale to at most 384 pixels wide with the exporter's
aspect-ratio rounding, encode JPEG quality 88. Decode those JPEG bytes to sRGB
without applying EXIF rotation. This step reproduces what Python actually saw.

Then use the separable antialiased bilinear filter matching Pillow's RGB resize:
shorter edge 176, proportional longer edge truncated, normalized triangle
weights quantized to 22 bits, uint8 rounding after each axis. The implementation
is based on the arithmetic in [Pillow's resampler](https://github.com/python-pillow/Pillow/blob/11.3.0/src/libImaging/Resample.c).
Crop 160x160 at `Math.rint((resizedDimension-160)/2.0)` (ties to even), convert
RGB to float32 with multiplication by float32(1/255), subtract
`[.485,.456,.406]`, divide by `[.229,.224,.225]`, and store contiguous CHW
planes inside each frame. The generic Android scaled-bitmap function is not
used for the 176-pixel resize.

## Parity and errors

`make_android_fixtures.py` copies five unchanged held-out JPEG sequences: clear
REAL_SWING, clear PRACTICE_SWING, clear NOT_A_SWING, the nearest-to-0.50 negative,
and the accepted model's PRACTICE_SWING false negative. It also exports decoded
RGB oracles, full little-endian float32 tensors, SHA-256 hashes, selected values,
geometry, statistics, timestamps, and frozen Python/ONNX probabilities. These
fixtures are retrospective and never inserted into prospective prediction data.

The JVM suite requires all five lossless-oracle tensors to be byte-identical.
The device harness checks geometry/timestamps and all tensor elements, records
min/max/mean and selected values, and isolates JPEG decoder differences using
the lossless RGB oracle. Lossless tensor tolerance is 1e-6. JPEG tensor guards
are max 0.06 / mean absolute 0.006; the separate, mandatory end-to-end probability
tolerance remains **1e-3 for every original-JPEG candidate**, and for its oracle.
These decoder guards are in normalized tensor units, not probability units.

The first uncached live inference runs the fixture gate off the UI thread. A
failure returns VERIFIER_ERROR and displays the failure; it cannot produce a
validated prediction. The Lab also exposes an explicit fixture action. Its
complete diagnostic report is `files/debug/swing-verifier-v2-parity.json`.
Missing source/model, bad contracts, extraction, or inference failures remain
errors with null probability, never NOT_SWING. Candidates remain visible.

## Persistence and evaluation

`files/debug/swing-detection-dataset.json` stores the deployment marker and
append-only prediction records. A successful record is immutable and keyed by
candidate identity + model SHA + preprocessing version + sampling version.
It includes candidate/capture IDs, P(SWING), predicted class, completion time,
candidate generation time, deployment time, cohort, prior-label flag, parity
status, and timings. Explicit verification may retry a technical error; the
earlier error record remains. Label changes never invalidate inference.

The deployment marker is the first successful load by this verifier-enabled
debug build, retained across app updates. A prospective candidate must have
both capture and candidate analysis times strictly after that marker, no prior
label, and prediction completion strictly before the first persisted label.
Old captures newly reanalyzed are conservatively retrospective. Existing labels
migrate with their original first-label time; relabeling retains that time.
Do not clear app data or uninstall between deployment and the range session.

Evaluation only joins matching successful, parity-validated predictions to a
subsequent first label. REAL_SWING and PRACTICE_SWING map to SWING; NOT_A_SWING
maps to NOT_SWING; PARTIAL_SWING and BAD_DETECTION are excluded. Previously
labeled candidates cannot become eligible by relabeling them after inference.
Prospective and retrospective cohorts have separate counts, capture-group
counts, confusion matrices, accuracy, SWING precision/recall, NOT_SWING recall,
F1, and complete FP/FN details. The UI displays both; the report is saved to
`files/debug/swing-verifier-v2-evaluation.json`. Empty cohorts show zero counts;
they are not validation evidence.

Timing uses a monotonic clock: video extraction, preprocessing (including the
training JPEG preparation), ONNX (including session initialization/hash/contract
checks), sigmoid postprocessing, and total candidate verification. Fixture-gate
startup is separate from candidate timing. All extraction/preprocessing/ONNX
work runs on `Dispatchers.Default`; persistence runs on `Dispatchers.IO`.

## Build, install, and physical prospective procedure

From the repository root with JDK 17+ and the Android SDK configured:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
git diff --check
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class com.golfcam.app.data.swing.SwingVerifierV2DeviceTest com.golfcam.app.test/androidx.test.runner.AndroidJUnitRunner
```

1. Launch the updated debug app before recording new range captures. This writes
   the deployment marker. Open Settings → developer tools → Swing Detection Lab.
2. Tap **Validate Swing Verifier v2 Fixtures**. Require **PASS** on this physical
   device. Inspect the diagnostic JSON if it fails; do not count live predictions
   as validated. Preserve the report with device/build details.
3. Record a new Face-On session through the existing recording workflow. Include
   real swings, practice swings, and hard negatives (setup, waggles, walking).
   Keep the existing detector, ball workflow, and trim behavior unchanged.
4. Download/save the captures, then **Analyze All Saved Captures**. Advisory
   verification follows motion analysis. Or use **Verify All Motion Candidates
   (Face-On)**. Existing candidates remain in review regardless of prediction.
5. Open **Review Unlabeled**. Wait for the persisted prediction or visible error
   before labeling. Verify the candidate says PROSPECTIVE, then label from the
   video itself. Never copy the model's class into human ground truth. The normal
   review shows verifier, human label, and ball state separately; Advanced exposes
   P(SWING), versions, timestamps, parity, and all timing fields.
6. Tap **Evaluate Swing Verifier v2 Against Labels**. Use the PROSPECTIVE cohort
   as the next-session evidence. Inspect every FP and FN, especially practice
   swings. Record metrics without changing the 0.50 threshold.
7. Export the three evidence files without clearing storage:

```powershell
adb shell run-as com.golfcam.app cat files/debug/swing-detection-dataset.json
adb shell run-as com.golfcam.app cat files/debug/swing-verifier-v2-parity.json
adb shell run-as com.golfcam.app cat files/debug/swing-verifier-v2-evaluation.json
```

Fixture performance/parity is not new prospective accuracy. A real range session
with newly generated candidates and subsequent independent human labels is still
required to obtain that evidence.
