# Sports Mobile Studio

**Two camera angles, one phone and a shared playback timeline.**

I built Sports Mobile Studio to answer a question about reviewing a golf swing. If the club reaches impact in one recording, how do I find the same instant in the other?

I put a Raspberry Pi camera face-on and another down the line. The Android and iOS apps share the same workflow. Check both views, start and stop a recording, then bring the two clips back to the phone for review. Each camera records locally. This keeps the full-resolution recording off the wireless network until the swing is over.

The project is a working prototype. **GolfCam** is its development name, which still appears in package names, project files, services and commit messages.

[Android](GolfCam_Android_MVP/) · [iOS](ios/GolfCam-iOS/) · [Camera software](camera/) · [Swing experiments](GolfCam_Android_MVP/tools/swing_verifier/) · [Engineering walkthrough](docs/reviewer-guide.md) · [Test results](docs/validation.md)

## A guide to the development history

The history follows the prototype from its early camera-control experiments to the two mobile applications. This edition preserves the order and parent relationships of 97 original commits, including a separate documentation branch. The release process removed the shared setup credential, private contact details, generated app packages, recordings and uncleared weights from the historical trees. Some commits consequently have an empty diff. Rewritten commit IDs differ from the originals and the historical signatures remain in the private archive. Later integration, compatibility, testing and documentation commits identify the release work separately.

[Architecture](docs/architecture.md) · [Reproduction guide](docs/reproduction.md) · [Experiment results](docs/ml-results.md) · [Credits and notices](ATTRIBUTION.md)

## How a recording works

```mermaid
flowchart TB
    phone["Android or iOS controller"]
    face["Face-on Pi<br/>Camera Module 3"]
    dtl["Down-the-line Pi<br/>Camera Module 3"]
    bank["Paired recordings on the phone"]
    review["Review · align · trim"]

    phone -->|HTTP control| face
    phone -->|HTTP control| dtl
    face -.->|RTSP preview| phone
    dtl -.->|RTSP preview| phone
    face -->|MP4 after stop| bank
    dtl -->|MP4 after stop| bank
    bank --> review
```

1. **Identify the cameras.** The phone checks the device identity and role of each Pi. A device keeps its role even if the hotspot assigns it another address.
2. **Frame the shot.** Each Pi serves an on-demand 640 × 360 preview at 15 fps through MediaMTX. I use the lower resolution for positioning the cameras.
3. **Hand the camera to the recorder.** The preview and recorder compete for the same sensor. The Pi stops preview, starts `rpicam-vid` and records H.264 locally. The [default profile](camera/config/default.json) is 1280 × 720 at 30 fps and 12 Mb/s.
4. **Collect the pair.** The Pi finalises the recording as an MP4 and attempts to restore preview. The phone waits for a ready state and a completed file on each Pi, downloads both clips and retains their timing information.
5. **Review the motion.** The apps let me compare angles and isolate a swing. One useful test is to pause at an event visible in both views, step through the surrounding frames and check the offset again near the end of the clip.

### Why the timing matters

A phone can send two start requests close together, but camera startup time varies. The Pi reports when it starts the recording process. Build 10 also reports when encoded data is flowing and, where camera metadata and presentation timestamps agree, when the first frame was captured.

The [iOS timing model](ios/GolfCam-iOS/GolfCam-iOS/Models/CameraModels.swift) uses first-frame timestamps when **both** angles have valid data. Otherwise it can use the pair of launch timestamps, with a phone-side estimate when the reported offset falls outside the observed request timing. The review screen supports manual correction. [Android](GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/RestCameraRepository.kt) uses the launch timestamps. The cameras have independent clocks, so neither path guarantees frame synchronisation.

## Hardware and software

Each camera prototype uses a Raspberry Pi Zero W or WH, a Camera Module 3 Standard with a ribbon cable, a Pimoroni LiPo SHIM and a 1,200 mAh LiPo battery. I iterated on the printed enclosure to hold the module, attach the unit to a tripod and secure the battery. CAD files are separate from this software repository. I have no verified runtime figure for the final assembly.

| Component | Implementation and a useful starting point |
| --- | --- |
| Raspberry Pi | Python and Flask expose the [recording state machine](camera/src/app.py). [Provisioning](camera/src/provision.py) joins a network. [MediaMTX](camera/mediamtx/mediamtx.yml) owns live preview. The services run under systemd. |
| Android | Kotlin and Jetpack Compose for the UI, Retrofit and Moshi for control, and Media3 for playback. Follow the [post-recording workflow](GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/PostStopSwingWorkflow.kt) from a completed pair to a candidate swing. |
| iOS | SwiftUI, URLSession and AVFoundation. The [RTSP reader](ios/GolfCam-iOS/GolfCam-iOS/Data/RTSPPreviewStream.swift) handles H.264 over TCP with VideoToolbox and a VLCKit fallback. The [capture coordinator](ios/GolfCam-iOS/GolfCam-iOS/Data/RestCameraRepository.swift) tracks both cameras independently. |

The control API uses HTTP on port `8080`. Preview uses RTSP over TCP on `8554` at `/preview`. The setup service uses `8090` on the setup access point. Use a trusted, isolated network. The control and preview protocols lack end-to-end protection.

## What I measured

I split the analysis into three questions. A region of high motion can be a rehearsal, a real shot or someone moving into position. Each experiment measures something different.

| Question | Method | What the experiment showed |
| --- | --- | --- |
| When did something move? | [Android frame differencing](GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/MotionSwingDetector.kt) and [iOS swing detection](ios/GolfCam-iOS/GolfCam-iOS/Data/SwingDetection.swift) propose intervals for review. | Setup movement can trigger a candidate. A person still needs to review the interval. |
| Can a model locate the ball? | I trained a YOLOv8n detector with 24 training and 22 validation images and experimented with [ONNX inference on Android](GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/OnnxGolfBallDetector.kt). | The highest logged validation mAP50–95 was **0.356** at epoch 44. This measures bounding-box localisation. It cannot establish whether a shot was struck. |
| Does a candidate contain a swing? | The [Swing Verifier](GolfCam_Android_MVP/tools/swing_verifier/verifier_model.py) uses ten ordered face-on frames, a frozen MobileNetV3-Small backbone and a classifier that combines mean and maximum features. | The selected model classified **32 of 33** validation candidates correctly at a threshold of 0.50. It missed one practice swing. A motion-score baseline classified 26 of 33 correctly. |

For the verifier, I labelled 48 real swings, 19 practice swings, 115 non-swings and four partial swings. I excluded the partials and counted both real and practice swings as positives. I kept entire capture groups together, giving 149 training examples from 23 groups and 33 validation examples from six groups. I compared pooling methods on that validation set. Performance on unfamiliar golfers and venues remains unmeasured.

I also checked the Android implementation against Python on [five physical-device fixtures](GolfCam_Android_MVP/tools/swing_verifier/ANDROID_V2_VALIDATION.md). It reproduced all five decisions, including the mistake. That test checks implementation consistency. The verifier is an advisory Android debug experiment. Its [input and export checks](docs/validation.md) are separate from the validation score. The recorded results come from the original experiments and depend on the original data and model versions.

## Run the software checks

Start with the camera tests or mobile Demo mode. A full recording session needs two configured cameras and a phone on the same network. Keep historical builds with shared setup credentials off public networks and out of distribution. The current source asks for a distinct setup passphrase for each camera. See [camera setup](camera/PROVISIONING.md). Recordings, model weights and identifying fixtures are withheld. The source builds without them. Some experimental features and original-data checks require those inputs.

**Raspberry Pi service** · From the repository root, use Python 3.11 in a virtual environment with FFmpeg available on the path. These host tests use simulated hardware.

```sh
python -m pip install pytest Flask numpy opencv-python-headless
python -m pytest -q camera/tests
```

**Android** · Open [GolfCam_Android_MVP](GolfCam_Android_MVP/) in Android Studio. Use SDK 36 and a compatible JDK such as 21. The minimum supported version is Android 8.0 (API 26). Run from the Android project directory, using `gradlew.bat` on Windows.

```sh
sh gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :app:assembleDebug :app:lintDebug
```

**iOS** · Open [GolfCam-iOS.xcodeproj](ios/GolfCam-iOS/GolfCam-iOS.xcodeproj) on macOS. Resolve the pinned VLCKit package, choose the `GolfCam-iOS` scheme and an iOS 17 or later simulator, then run **Product → Test**. Use a signed iPhone build for [camera acceptance checks](ios/Build-10-device-checklist.md).

**Machine learning** · From `GolfCam_Android_MVP`, run `python -m pytest -q -rs tools/swing_verifier`. The [experiment code](GolfCam_Android_MVP/tools/swing_verifier/) uses PyTorch, torchvision, Pillow, NumPy, ONNX and ONNX Runtime. Check which tests require original weights, images and reference tensors before interpreting the results.

## Known limitations

- **Physical validation.** Build 10 introduces a preview handoff on the Pi and a native iOS preview path. A simulator build cannot show whether both views recover after a recording. Repeated runs with an iPhone and two deployed cameras are still needed.
- **Only the latest recording is available.** The apps use `/status` to check for a finished video. The Pi now provides both `available` and `latestAvailable` at `/latest`. Both clients can read either key. Only the newest recording is retained on a Pi, so save it before recording again.
- **Trimming.** The corrected Android test passed on an H.264 clip without B-frames. The same test with reordered frames still failed the first-frame tolerance check. Keep the original recording when trimming.
- **Scope.** The analysis tools help find footage for review. They have no validated measure of swing quality or ball flight.

## Authorship and acknowledgements

I designed the two-camera workflow, assembled the hardware, iterated on the enclosure, collected and labelled data, chose the engineering approaches and evaluated the results. I used **ChatGPT and Codex** for research, technical guidance, troubleshooting, code generation, refactoring, automated testing and documentation. The repository includes AI-generated and AI-assisted code. I made the project decisions and evaluated the results. Codex also prepared the history sanitisation, compatibility changes, release checks and documentation for this edition.

[Michael Klements’ Pi Zero camera project](https://youtu.be/ll5d342QaCY) inspired the initial prototype. The camera stack uses [Raspberry Pi camera applications](https://github.com/raspberrypi/rpicam-apps), [MediaMTX](https://github.com/bluenviron/mediamtx), MKVToolNix and FFmpeg. The iOS preview uses [VLCKit](https://github.com/tylerjonesio/vlckit-spm) for compatibility. Demo playback references the Blender Foundation’s *Big Buck Bunny*. The model experiments use [Ultralytics YOLO](https://www.ultralytics.com/license), a Roboflow annotation export, [torchvision MobileNetV3-Small](https://docs.pytorch.org/vision/stable/models/generated/torchvision.models.mobilenet_v3_small.html) and ONNX Runtime. See the [attribution and distribution notes](ATTRIBUTION.md) for the materials retained in this repository. Android image preprocessing follows [Pillow’s RGB bilinear resampling](https://github.com/python-pillow/Pillow/blob/11.3.0/src/libImaging/Resample.c).
