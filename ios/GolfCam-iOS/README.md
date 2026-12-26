# GolfCam for iOS

Native SwiftUI companion to the existing GolfCam Android app. The apps are deliberately separate implementations of the same product and communicate with the unchanged Raspberry Pi REST API.

## Requirements

- macOS with Xcode 15 or newer
- iOS 17 or newer
- A physical iPhone on the same Wi-Fi network as both cameras for REST/discovery testing
- Face-On and DTL cameras exposing port 8080

Networking uses `URLSession`, discovery uses `Network.framework`, recorded-video playback uses `AVPlayer`, persistence uses app-private Application Support storage, and UI uses SwiftUI. Camera previews use Network.framework for RTSP/TCP and VideoToolbox for H.264. The existing VLCKit 3.6 package provides compatibility retries and Demo playback.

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
7. Submit `POST /record/start` to both cameras concurrently and collect launch timestamps when available.
8. Record until the user presses Stop, then submit `POST /record/stop` to both and poll until both videos are ready.
9. Download both files concurrently into `.part` files, validate and atomically rename them, then persist `timing.json`.
10. Analyze Face-On for swing candidates, preview candidates against both synchronized raw files, and export the chosen window into a new processed pair or review the unchanged raw pair.

## Add GolfCam system

The app joins a camera's `GolfCam-Setup-*` network with Apple's Hotspot Configuration API, reads the port-8090 provisioning service, sends home-network credentials without logging or saving the password, rediscovers the camera by persistent `deviceId`, and onboards two distinct cameras. It assigns exactly one Face-On and one DTL role through `PUT /device/role`, verifies both identities, and stores device IDs separately from replaceable IP-address hints.

iOS does not expose a public nearby-Wi-Fi scan API, so the setup SSID printed on the camera must be entered before iOS displays its join prompt. Home Wi-Fi choices still come from the camera's cached scan, with manual secured/open SSID entry available. Saved cameras can be removed, onboarding reset, and Change Wi-Fi reconnects using the saved device identity.

The Hotspot Configuration capability must be enabled for the selected signing team.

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
        ├── dtl.mp4
        ├── timing.json
        ├── selected-swing.json  (if a swing was saved)
        └── processed/           (exported swing clips)
```

Incomplete downloads are removed. The Video Bank lists only folders containing both finished files.

## Review behavior

Linked review and swing processing use the two first-frame capture times when both are valid. If either is unavailable, both views use the existing launch-based calculation. Older captures still open without the new keys. **Review controls → Synchronization** shows both signed offsets, the automatic source, the current files' media origins and the applied seek offset. See [Build 10 verification](../Build-10-verification.md) for the calculation and device checks.

The review screen owns two independent `AVPlayer` instances and supports linked or independent seeking, exact frame stepping, 0.25×/0.5×/1× playback, impact markers, manual impact synchronization, pinch zoom, reset-to-start, Face/DTL maximise, split view, portrait, and landscape.

Both camera modules are mounted 90° sideways. The stored MP4 remains unchanged; `UprightPlayerSurface` applies a 90° clockwise SwiftUI/Core Animation display transform to each AVPlayer surface. Controls and gesture coordinates are outside that rotated layer.

Review also supports freehand, line, and circle annotations; independent pan/zoom; portrait stacking; and saving either both original MP4s or upright annotated copies to Photos.

## Debug swing-detection lab

Debug builds expose Settings â†’ GolfCam Developer Tools â†’ Swing Detection Lab. It analyzes saved captures sequentially, imports external movies into private storage, resumes candidate review, records real/practice/partial/not-a-swing/bad-detection labels and missed-swing flags, persists results atomically, and exports a deterministic verifier-training manifest. Raw video bytes are never embedded in the dataset JSON.

## Camera setup and alignment

Settings exposes independent 0°/90°/180°/270° preview rotation for each camera. Camera Setup reads `GET /config`, preserves server-owned fields, updates bitrate and auto/manual shutter through `PUT /config`, handles busy responses, and can restore the Android app's recommended recording values.

Alignment opens both `rtsp://<camera-host>:8554/preview` feeds, applies the configured rotations, and provides framing guides, pause/resume, and refresh. Leaving closes both sessions before dismissal. Immediate recording depends on the [camera handoff update](../../camera/deploy/preview-transition.md). The prior server can leave the camera busy after the last viewer disconnects. See the [device checklist](../Build-10-device-checklist.md).

## Physical-device checks

After the first Xcode build, verify on the real iPhone:

- local-network permission is granted;
- cached, configured, and subnet discovery each identify the expected roles;
- both cameras accept a recording simultaneously;
- processing reaches ready before timeout;
- both MP4 downloads exceed 100,000 bytes and appear in the Video Bank;
- linked sliders, frame stepping, speeds, impact sync, pinch zoom, split/maximise, and both orientations behave correctly;
- display rotation is clockwise and upright in split and full-screen views.

## Internal TestFlight build

Use the manual **GolfCam iOS Internal TestFlight** workflow on the iOS build branch. It builds the shared Release scheme with Xcode 26.2 and uses Codemagic's project build number for `CFBundleVersion`. If version 1.0 already has builds from another uploader, ensure the next project build number exceeds the highest uploaded number.

In the Codemagic app's environment variables, create or reuse the group `golfcam-ios-signing`. Store a persistent RSA distribution certificate private key as the secret `CERTIFICATE_PRIVATE_KEY`. The existing `SportsMobileStudio` integration supplies App Store Connect authentication. The workflow uses the certificate key to reuse or create a distribution identity and fetch or create an App Store profile. If it reports a missing Hotspot entitlement, regenerate the profile for `com.golfcam.ios` with Hotspot Configuration enabled.

After Apple processes the upload, open **Sports Mobile Studio → TestFlight**, complete any export compliance prompt, and add the build and your Apple Account to an internal testing group. Open the invitation in TestFlight on your iPhone, install GolfCam, select REST mode in Settings, and run the physical-device checks above.
