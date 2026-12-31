# Build and test the project

## Raspberry Pi

From the repository root, install FFmpeg on the executable search path. In a Python environment install pytest, Flask, NumPy and opencv-python-headless and run:

~~~sh
python -m pytest -q -rs camera/tests
~~~

Tests use simulated camera and NetworkManager operations, temporary files and synthetic video. The separate detector can process your own recording with FFmpeg or OpenCV. Camera capture needs Raspberry Pi OS, a camera, rpicam-vid, mkvmerge, FFmpeg and MediaMTX. The AP provisioner also invokes NetworkManager, hostapd and dnsmasq. [Service configuration](../camera/README.md) · [Per-camera credentials](../camera/PROVISIONING.md)

## Android

From GolfCam_Android_MVP, set ANDROID_HOME to your SDK and install platform 36 and the build tools requested by Gradle. Use the checked-in wrapper (distribution 8.13). On Windows run:

~~~powershell
.\gradlew.bat :app:testDebugUnitTest :app:testReleaseUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintDebug :app:lintRelease
~~~

On macOS/Linux use `sh gradlew` in place of the Windows launcher. Use `--offline` only with populated dependency and wrapper caches. Demo playback needs network access to the sample media. REST capture and guided provisioning need real devices. For instrumentation, use a disposable emulator with an explicit test video as shown below.

The Kotlin ball detector expects a compatible full-frame ONNX graph in `app/src/main/assets/golfball_v1.onnx`. The frozen-model identity test checks the historical hash. Ball inference reports an unavailable model if missing. Motion proposal, trimming code, legacy blob analysis and review remain inspectable without weights. The advisory debug verifier checks the SHA of `app/src/debug/assets/swing_verifier_v2.onnx` at build and session creation. Historical pixel parity additionally needs `app/src/debug/assets/verifier_v2_fixtures/`. The release source set has no verifier engine. Privately obtained compatible models need appropriate rights. New verifier weights require a new identity and independent parity validation. [Ball loader](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/OnnxGolfBallDetector.kt) · [Debug verifier](../GolfCam_Android_MVP/app/src/debug/java/com/golfcam/app/data/swing/AndroidSwingVerifierV2.kt)

Three JVM tests declare assumptions for withheld inputs: the ball asset hash, verifier asset hash and Python-oracle frame tensors. With the files present they run the original assertions. The device parity test also declares its asset prerequisites. The two other instrumentation tests need a playable local MP4 longer than eight seconds. Use your own video or generate a 12-second H.264 test pattern outside the checkout:

~~~sh
ffmpeg -f lavfi -i testsrc2=size=320x240:rate=30 -t 12 -c:v libx264 -pix_fmt yuv420p -g 30 generated.mp4
~~~

Repeat with `-bf 0` before the output name for the comparison without B-frames. With a single test emulator connected, run the following from GolfCam_Android_MVP and supply the path to the generated file. The pipe runs inside the emulator shell.

~~~sh
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb push generated.mp4 /data/local/tmp/generated.mp4
adb shell run-as com.golfcam.app mkdir -p files
adb shell "cat /data/local/tmp/generated.mp4 | run-as com.golfcam.app tee files/generated.mp4 > /dev/null"
~~~

To specify the synthetic input explicitly:

~~~sh
adb shell am instrument -w -e golfcamSourcePath /data/user/0/com.golfcam.app/files/generated.mp4 com.golfcam.app.test/androidx.test.runner.AndroidJUnitRunner
~~~

Generated video exercises playback and trim behaviour. The original physical handset fixture result is recorded separately.

## iOS

On a Mac with Xcode and a compatible iOS 17+ simulator, open the Xcode project, resolve its pinned Swift package, choose the GolfCam-iOS scheme and select Product → Test. Equivalently, from ios/GolfCam-iOS, list simulator destinations and substitute one of their IDs:

~~~sh
xcodebuild -project GolfCam-iOS.xcodeproj -scheme GolfCam-iOS -showdestinations
xcodebuild -project GolfCam-iOS.xcodeproj -scheme GolfCam-iOS -destination "platform=iOS Simulator,id=$SIMULATOR_ID" CODE_SIGNING_ALLOWED=NO test
~~~

The empty icon slot is intentional. The simulator target omits the primary icon setting. A distribution build needs a cleared icon and a restored AppIcon build setting and separate signing setup. The Windows validation covers Swift syntax and project structure. A Mac build, simulator XCTest run and a two-camera iPhone trial remain open. [Pinned package](../ios/GolfCam-iOS/GolfCam-iOS.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved) · [Physical acceptance](../ios/Build-10-device-checklist.md)

## ML and historical evidence

The source-only ML suite generates frames and an untrained MobileNetV3-Small checkpoint locally. It tests preprocessing, invalid checkpoint rejection, deterministic ONNX export, CPU inference parity and failure handling. One extra test runs the original frozen 33-candidate comparison only when the private checkpoint, manifest and input frames are supplied. Generating the original training or evaluation scores requires the private datasets, labels, splits and the appropriate pretrained weights. The ball training run used Ultralytics tooling outside this source tree. The original Kotlin inference implementation, aggregate scores and verifier training code are included. [Environment and commands](../GolfCam_Android_MVP/tools/swing_verifier/README.md) · [Results and limitations](ml-results.md)


For a recording with no B-frames, add `-bf 0` to the FFmpeg generation command before the output file. For the regression case use `-bf 3`. See [validation and limitations](validation.md).
