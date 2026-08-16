# GolfCam for iOS

Native SwiftUI companion to the existing GolfCam Android app. The apps are deliberately separate implementations of the same product and communicate with the unchanged Raspberry Pi REST API.

## Requirements

- macOS with Xcode 15 or newer
- iOS 17 or newer
- A physical iPhone on the same Wi-Fi network as both cameras for REST/discovery testing
- Face-On and DTL cameras exposing port 8080

Networking uses `URLSession`, discovery uses `Network.framework`, recorded-video playback uses `AVPlayer`, persistence uses app-private Application Support storage, and UI uses SwiftUI. Live RTSP alignment uses `VLCKitSPM` (VLCKit 3.6) because AVFoundation does not support the cameras' RTSP stream.

## Build and test

1. Open `GolfCam-iOS.xcodeproj` in Xcode.
2. Select the `GolfCam-iOS` scheme.
3. Choose an iOS 17 simulator for Demo mode, or a signed physical iPhone target for REST mode.
4. Set the development team under Signing & Capabilities if Xcode requests it.
5. Build with **Product > Build** (`⌘B`).
6. Run unit tests with **Product > Test** (`⌘U`).

Xcode resolves and downloads VLCKit the first time the project is opened. The binary dependency is large, so the initial resolve can take several minutes.

Command-line equivalents on macOS:

```sh
xcodebuild -project GolfCam-iOS.xcodeproj \
  -scheme GolfCam-iOS \
  -sdk iphonesimulator \
  -destination 'platform=iOS Simulator,name=iPhone 15' \
  build test
```

This repository was generated on Windows, where Apple’s SDK and `xcodebuild` are unavailable. The first macOS/Xcode build is therefore the required final compiler and simulator validation.

## Camera workflow

REST mode follows the Android workflow:

1. Check cached Face-On and DTL URLs.
2. Check the editable URLs from Settings.
3. If either role is missing, inspect Wi-Fi interface `en0`, calculate its real IPv4 prefix, and scan a bounded set of local hosts.
4. Probe TCP port 8080 with bounded concurrency.
5. Call `GET /health`, identify `face` and `dtl`, then cache successful URLs.
6. Enable Record only when both cameras are healthy and ready.
7. Submit both `POST /record` requests concurrently with `{"durationMs":10000}`.
8. Poll both `/status` endpoints until both are ready or the 45-second timeout expires.
9. Download both `/download/latest` files concurrently into `.part` files, retry transient network failures with 1/2/4-second backoff, reject files smaller than 100,000 bytes, then atomically rename them.
10. Open the two local files in dual review.

The iPhone will show Apple’s local-network permission prompt the first time REST discovery is used. Allow it. The Info.plist enables cleartext only for local networking; it does not globally allow arbitrary HTTP traffic.

Default editable URLs:

- Face-On: `http://192.0.2.11:8080`
- DTL: `http://192.0.2.12:8080`

## Video storage

Completed REST captures are private to the app:

```text
Application Support/
└── captures/
    └── <ISO-8601 capture id>/
        ├── face.mp4
        └── dtl.mp4
```

Incomplete downloads are removed. The Video Bank lists only folders containing both finished files.

## Review behavior

The review screen owns two independent `AVPlayer` instances and supports linked or independent seeking, exact frame stepping, 0.25×/0.5×/1× playback, impact markers, manual impact synchronization, pinch zoom, reset-to-start, Face/DTL maximise, split view, portrait, and landscape.

Both camera modules are mounted 90° sideways. The stored MP4 remains unchanged; `UprightPlayerSurface` applies a 90° clockwise SwiftUI/Core Animation display transform to each AVPlayer surface. Controls and gesture coordinates are outside that rotated layer.

Review also supports freehand, line, and circle annotations; independent pan/zoom; portrait stacking; and saving either both original MP4s or upright annotated copies to Photos.

## Camera setup and alignment

Settings exposes independent 0°/90°/180°/270° preview rotation for each camera. Camera Setup reads `GET /config`, preserves server-owned fields, updates bitrate and auto/manual shutter through `PUT /config`, handles busy responses, and can restore the Android app's recommended recording values.

Alignment opens both `rtsp://<camera-host>:8554/preview` feeds, applies the configured rotations, and provides framing guides, pause/resume, and refresh. Leaving releases both VLC players and observes the same 11-second camera-release window as Android before returning to recording.

## Physical-device checks

After the first Xcode build, verify on the real iPhone:

- local-network permission is granted;
- cached, configured, and subnet discovery each identify the expected roles;
- both cameras accept a recording simultaneously;
- processing reaches ready before timeout;
- both MP4 downloads exceed 100,000 bytes and appear in the Video Bank;
- linked sliders, frame stepping, speeds, impact sync, pinch zoom, split/maximise, and both orientations behave correctly;
- display rotation is clockwise and upright in split and full-screen views.

The app icon asset intentionally contains an Xcode placeholder slot. Add final 1024×1024 artwork before App Store distribution.
