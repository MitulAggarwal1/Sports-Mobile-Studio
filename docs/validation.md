# Verification of the sanitised source

**31 December 2026** · Windows host · Android API 34 emulator · No camera deployment

The Android and camera checks ran on a clean source export with no private model, camera credential or media dataset. Python test data was generated locally. The final Gradle wrapper is the verified 8.13 distribution wrapper. The build and lint tasks also passed after selecting that wrapper.

| Area | What was verified |
| --- | --- |
| Raspberry Pi | 119 tests and 24 subtests passed. These include paired recording state, setup failures, service handoff and the two availability fields on success and HTTP 404. |
| Android | Debug and release each collected 267 JVM tests. Each passed 264 and skipped three model and tensor checks. Debug, unsigned release and instrumentation packages built. Both lint variants reported zero errors, 18 warnings and two hints. Local HTTP access is still broadly enabled in the Android network policy. |
| Cross-platform JSON | Android Moshi and the Swift response types each decoded 16 responses from the Flask test client and five compatibility examples. The clients now accept legacy `available` and current `latestAvailable`. A current false value takes priority. The Android HTTP test also verifies the missing-file status and response cleanup. |
| ML | 30 host tests passed. One parity test needs the original checkpoint and private validation inputs and was skipped. The three warnings concern the ONNX exporter. Generated-weight checks do not remeasure the historical model's accuracy. |
| iOS | Swift syntax checks covered 40 source and test files. Property lists, project file references, the shared scheme and package lock were checked. The Foundation decoder and subnet examples ran on Windows. The full iOS app and XCTest require macOS and Xcode. Prior simulator and TestFlight results were for a different private revision. |

## Why one Android device test still fails

I tested two encodings of a generated 12-second H.264 pattern at 320 × 240 and 30 fps. The test now provides a full compressed sample buffer to MediaExtractor. It reaches the trimmer on both encodings.

| Input | Review playback | Trim from 7.330 s | Frozen verifier |
| --- | --- | --- | --- |
| B-frames disabled | Passed | Passed | Skipped |
| B-frames enabled | Passed | **Failed** the first-frame tolerance check | Skipped |

Packet inspection shows the B-frame stream presents a packet timestamp of 7.366667 s before one at 7.333333 s in decode order. The [production trimmer](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/AndroidMp4Trimmer.kt) rejects the result. The [instrumentation test](../GolfCam_Android_MVP/app/src/androidTest/java/com/golfcam/app/data/swing/FrameAccurateMp4TrimmerDeviceTest.kt) retains the original acceptance tolerance. A fix must account for presentation order and preserve the original recording.

## What remains open

Run the Xcode tests and the [two-camera physical checklist](../ios/Build-10-device-checklist.md) before claiming hardware acceptance. On both phones verify provisioning, live motion, two independent recordings, restoration after a preview fault, a second capture, playback and drift. The Android timing path still uses launch timestamps. Use an isolated network for control and preview.

[Reproduction guide](reproduction.md) · [Historical ML evidence](ml-results.md) · [Attribution](../ATTRIBUTION.md)
