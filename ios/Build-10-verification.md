# GolfCam iOS Build 10 review

> Historical engineering record. Commit IDs and CI details refer to the private development graph. The release copy uses example addresses and an inactive workflow template. Follow the [current test notes](../docs/validation.md) for results on the sanitised source.

This candidate targets version 1.0 on `ios/testflight-distribution` from `1c5fc2c`. Debug and Release default to build 10 in Xcode. The existing Codemagic TestFlight workflow overrides that default with `PROJECT_BUILD_NUMBER`. Confirm the counter and the existing App Store Connect availability check before distribution.

**Status** — Build 10 source candidate. The live iPhone preview, real camera handoff and deployment remain unverified. See the [physical acceptance checklist](Build-10-device-checklist.md) and [camera deployment and rollback](../camera/deploy/preview-transition.md).

## Preview investigation

The supplied Windows results establish two working H.264 Main feeds at 640 × 360, 15 fps over TCP. They do not establish reachability or rendering on an iPhone. The checked-in MediaMTX configuration already uses TCP, an on-demand camera source and a 15-frame IDR period. No transcoder, additional camera process or new Pi transport was added.

- At `865519c` SwiftUI updates could repeat play or pause. At `e67adaf` playback started in view creation. At `1c5fc2c` startup waited for a nonempty window attachment and used independent retries, but the attach callback ran only once. VLCKit 3.6 already requested TCP and 250 ms caching. A playing or buffering player with no advancing displayed-picture counter could remain black. A separate TCP probe could never establish successful RTSP negotiation.
- The server log alone cannot distinguish a negotiation fault from a shutdown race. An [upstream gortsplib report](https://github.com/bluenviron/gortsplib/issues/1108) describes the same message after TEARDOWN when late RTCP arrives. No matching packet trace or iPhone console proves the cause in these sessions.
- The new first attempt uses a per-camera Network.framework connection to the verified REST host on TCP 8554. It negotiates the H.264 track, honours the returned interleaved channels, separates RTP from RTCP, keeps the session alive with OPTIONS and sends TEARDOWN on release. It sends no client interleaved packets. This is a camera-specific subset of [RTSP/1.0](https://www.rfc-editor.org/rfc/rfc2326.html) and [H.264 RTP packetization](https://www.rfc-editor.org/rfc/rfc6184.html).
- The parser accepts single NAL, STAP-A and FU-A packets. It waits for SPS, PPS and an IDR on startup and after loss. A separate [VideoToolbox decompression session](https://developer.apple.com/documentation/videotoolbox/vtdecompressionsession-api-collection) per angle decodes away from the main actor. Each surface receives the resulting image only while attached and sized. Native display counts track image assignments to the visible view, while VLC uses its displayed-picture counter. Neither is independent evidence of visible motion.
- Startup, stalled output and media with no complete picture have separate bounded retry conditions. The [existing VLCKit dependency](https://github.com/tylerjonesio/vlckit-spm/releases) remains available for compatibility and a software-decoder request. Demo stays on VLC. A previously live native session can reconnect natively. Each camera retains its own owner token, so an old surface cannot stop its replacement. Connection details carry the stage and previous native failure into fallback.
- The native reader targets the supplied unauthenticated, video-only, low-delay H.264 endpoint. It does not implement general RTSP authentication, audio, HEVC, UDP or B-frame reordering. Test power consumption, output latency and thermal load with both decoders running. The personal hotspot, Local Network permission, routing, on-demand Pi source and VLC fallback still require device tests.

## Camera ownership

The previous worker ignored systemctl failures, killed processes by name and could mark a recording ready before restoring preview. Both exits from Alignment now stop the players before dismissing. The previous fixed 11-second delay is removed. Use the approved server update before testing immediate recording. Older servers may still hold the camera after a viewer disconnects.

The worker requests a checked noninteractive stop, verifies the loaded unit is inactive/dead with MainPID 0, and only then replaces previous files and launches its own encoder. It reaps only that child. On updated servers iOS waits for actual H.264 output using the optional `recordingActive` flag while keeping the original phone launch observation separate. Legacy servers retain launch confirmation. An accepted HTTP 200 during finalization is valid. A lost stop reply can be reconciled with the same launch and completed video.

The worker attempts preview restoration on success or failure and holds its reservation until the service check completes. A local RTSP OPTIONS response verifies the listener without opening the camera. A restore-only failure preserves the finished recording and reports `previewError` in status, logs and iOS swing selection. If recording also failed, the error includes both failures. The polkit rule, service drop-in, command paths, time budgets, real camera release, successful restoration and rollback are untested on the Pis.

## Automatic timing

The app saves each camera's final `firstFrameCapturedAt` alongside the original `recordingStartedAt` and phone observations in `timing.json`. New downloads and Video Bank use the same selection rule.

1. Use first-frame capture for **both** files if both values fall within the server's Unix-seconds range of 1,000,000,000 inclusive to 4,000,000,000 exclusive. The two camera clocks may differ.
2. Otherwise use the original launch calculation for **both** files. The phone's observation range applies only to launch. A launch difference more than 50 ms outside that range uses the phone midpoint if the range is at most 200 ms wide. A wider conflicting range leaves automatic timing unavailable.
3. Without a usable pair, linked review starts at media zero and the raw files remain available. Synchronized trimming needs both origins. Existing recordings need no migration.

The signed offset is **Face-On origin minus DTL origin**. Add it to the Face-On player position to get the linked DTL position. Swing detection and candidate preview use the same raw origins. For each trimmed file, add its first included source sample time and subtract the first exported presentation time. Video Bank restores those clip origins directly. A saved impact correction adds the same adjustment to either pair.

Open **Review controls → Synchronization** to see the automatic source, both measured offsets, the phone launch range when available, the current media offset and the applied seek offset. A manual correction changes the applied value. The measurements do not establish inter-camera clock accuracy.

## Supplied recording

The original repository camera source matched the supplied original script after newline normalization. The staged timing-only version matched the supplied updated script. The additional ownership changes are layered on that version. No camera deployment was performed.

Offline FFmpeg analysis of the two supplied MP4s found the three strongest distinct brightness increases per camera, grouping peaks within 250 ms. Both files start at presentation time zero. The final status responses give **−47.112 ms** for encoder launch and **−99.029 ms** for first-frame capture.

| Face-On event | DTL event | DTL − Face-On | Launch residual | First-frame residual |
| ---: | ---: | ---: | ---: | ---: |
| 0.633 s | 0.500 s | −133 ms | −85.9 ms | −34.0 ms |
| 3.932 s | 3.799 s | −133 ms | −85.9 ms | −34.0 ms |
| 7.064 s | 6.966 s | −98 ms | −50.9 ms | +1.0 ms |
| **Mean absolute error** | | | **74.2 ms** | **23.0 ms** |

Residual equals DTL event time minus the predicted DTL position. This comparison describes one recording. It does not measure iPhone playback accuracy.

## Windows checks

| Check | Result |
| --- | --- |
| Swift 5.8.1 | All 40 Swift files parsed. The Xcode project and Info.plist passed plutil lint. A temporary Windows harness ran 36 project XCTest cases and two additional checks in debug and optimized builds. All passed. It used substitutes for Apple platform services and player behavior. |
| RTSP over loopback | Checksum-verified MediaMTX 1.19.2, a synthetic H.264 Main 640 × 360, 15 fps publisher, two independent Swift parser processes and a Python TCP bridge. FFmpeg decoded 150 + 60 + 60 frames in the first run. A longer run decoded 1,000 continuous frames and five reconnects of 150 frames each. The latter crossed the 55-second session timeout with keepalives and logged six session teardowns without an unexpected interleaved frame. The Windows compiler warned that Foundation Data lacks Sendable conformance in this toolchain. Both readers used one local publisher. This bypassed Network.framework, VideoToolbox and the physical network. |
| Additional Swift checks | Decoded the supplied before and after status files, reopened timing, checked the measured residuals, and exercised both offset signs, irregular frame steps, candidate windows and scheduled playback at 0.25×, 0.5× and 1× with mock players. |
| Camera service | `python -m pytest -q camera/tests` passed 117 tests and 24 subtests. Three simulated manual cycles exercised the Flask routes through download. Tests mocked the camera, conversion and service operations. Failure checks included authorization, stop verification, busy hardware, startup, restore errors and overlapping requests. |
| Deployment | The launcher, installer and documented commands passed syntax checks. Twelve simulated PowerShell runs covered both roles, successful install and rollback requests, local checksum mismatch, invalid transfer paths, transfer errors and remote failures. A JavaScript harness exercised 108 identity/action/unit/verb combinations. Only the two intended combinations received a grant from the new rule. A local MediaMTX listener answered OPTIONS without a publisher. No system policy, installer or rollback was applied. |
| Archive integrity | The launcher pins the SHA-256 in the [deployment guide](../camera/deploy/preview-transition.md). In an isolated WSL user namespace, both roles passed staging and fresh rollback extraction with the supplied archive. The checks rejected altered archives before extraction, repeated installs, unsafe modes and modified payloads. The harness redirected the staging path to temporary storage and stopped before any service operations. Live SSH, sudo authentication and Pi permissions remain unverified. |
| Android | `:app:testDebugUnitTest` passed 264 tests with a temporary build directory after the working directory denied access to generated output. The compiled Moshi adapter decoded all four supplied status files with and without the new transition fields and retained the launch times. |
| Swing verifier | `python -m pytest -q GolfCam_Android_MVP/tools/swing_verifier` passed 30 tests, with three PyTorch deprecation warnings. |

## Apple checks still required

Run **Product → Test** on an iPhone simulator with the shared **GolfCam-iOS** scheme. The full 40-test target includes four checks that need Apple frameworks for simultaneous H.264 decoding, real clip export and frame content, failed-export cleanup, and small-screen layout. Windows cannot type-check the Apple-specific integration, build, sign or run the iOS app.

On an iPhone, review a paired recording with visible shared events. Check both ends of the linked range, scrubbing from each angle, frame stepping and all playback rates. Compare the same event in candidate preview, the saved swing and raw footage after reopening. Mark impacts, reopen both sources and restore automatic timing. Check a legacy recording too. Record the residuals and selected source for each pair.
