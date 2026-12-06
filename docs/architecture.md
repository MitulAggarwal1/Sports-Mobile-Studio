# How two cameras produce one reviewable capture

Each Raspberry Pi owns its camera, encoder and latest recording. The phone owns the pair: it assigns the two roles, starts and stops capture, keeps both MP4s and maps events between the two playback timelines. The control API uses unauthenticated HTTP on a trusted local Wi-Fi network. A separate Wi-Fi setup service runs while a camera is being provisioned.

## Why capture moved onto the cameras

The private Mk1 archive contains a streaming command and screenshots from 2025 showing two RTSP paths, failed HLS playlist requests, subsequent segment delivery and packet loss. One WebRTC session closed because the H.264 stream contained B-frames. These observations document specific compatibility and delivery problems. They provide no end-to-end latency measurement.

The July 2026 Android history shows the transition from starting remote encoders over SSH (`c446dd0`) to REST capture and download (`76de14e`). The Pi implementation entered this tree at `9d802f0`. The current design still streams a low-resolution picture for aiming. Recording both full-quality files locally lets capture finish even when the phone has to retry a download. The pairing experiments before `dae0d11` are historical: the checked-in provisioner and mobile clients use the prototype setup flow. [Pi worker](../camera/src/app.py) · [Android capture coordinator](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/RestCameraRepository.kt)

## Hardware and enclosure

The local V3 setup manual lists a Pi Zero W/WH, Camera Module 3 Standard, 200 mm ribbon, Pimoroni LiPo SHIM and 1,200 mAh cell for each unit. Assembly photos show the camera board and ribbon connected to the Pi. The archived v2 case design has a vertical front camera plate, a separate retainer, a tripod boss and a removable lid with strap rails for the pouch cell. These details come from the build manual and case design notes held outside Git. The repository has no dimensioned as-built drawing, battery discharge test or record identifying the last enclosure fitted to each camera.

## Discovery and services

| Connection | What the phone or service does |
| --- | --- |
| Setup AP · HTTP 8090 | Provisions one camera at a time. The app submits network details, returns to the target Wi-Fi and rediscovers the camera there. A setup response accepting the request precedes verification of the new connection. |
| Shared LAN · HTTP 8080 | `GET /device` returns a persistent device ID and assigned role. Discovery checks known addresses and can probe the active IPv4 subnet. The phone associates a rediscovered address with its saved member ID. `PUT /device/role` assigns face-on or down-the-line. |
| Shared LAN · RTSP/TCP 8554 | MediaMTX opens the camera on demand at `/preview`. The checked-in preview settings are H.264, 640 × 360, 15 fps. MediaMTX releases the sensor before the recording process takes it. |
| Capture and retrieval · HTTP 8080 | `GET /health`, `GET /status` and `GET`/`PUT /config` support readiness and recording settings. `POST /record/start` and `POST /record/stop` control manual capture. `GET /latest` describes the latest file and `GET /download/latest` returns the MP4. `POST /record` is the older timed route. |

[Pi setup API](../camera/src/provision.py) · [Pi capture API](../camera/src/app.py) · [MediaMTX settings](../camera/mediamtx/mediamtx.yml) · [Android discovery](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/RestCameraDiscovery.kt) · [iOS discovery](../ios/GolfCam-iOS/GolfCam-iOS/Data/CameraDiscovery.swift)

## A recording from start to download

1. The phone finishes alignment and sends a start request to each Pi concurrently. Android confirms that both units entered recording and attempts to stop the pair if a start fails.
2. Each Pi clears the previous latest files, stops MediaMTX and launches `rpicam-vid`. It records H.264 and a per-frame timing sidecar. The defaults are 1280 × 720, 30 fps and 12 Mbit/s. The service imposes a 30-minute manual-recording limit.
3. A stop request triggers finalization on each camera. `mkvmerge` applies the camera timecodes to the H.264 stream. FFmpeg copies that stream into an MP4 without re-encoding. The service attempts to restore preview even after an error.
4. The phone polls until both cameras report ready and the files are available. Android downloads the two streams concurrently into temporary files, checks their sizes and promotes completed files. A subsequent capture replaces the Pi's latest files. The phone's local capture bank is where a pair can be retained.
5. On Android the post-stop workflow decodes the face-on recording, proposes motion windows and lets the user review the raw pair or a candidate. Selecting a candidate maps one window into both files. The Swing Verifier is a separate debug-lab experiment. [Capture tests including partial failure](../GolfCam_Android_MVP/app/src/test/java/com/golfcam/app/data/RestCameraRepositoryTest.kt) · [Post-stop workflow](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/PostStopSwingWorkflow.kt)

## What “synchronized” means here

Let `F` and `D` be the encoder launch timestamps reported by the face-on and down-the-line Pis. An event at face-on file time `t` maps to down-the-line file time `t + F − D`. For example, if the down-the-line encoder starts 0.10 seconds later, an event at 2.00 seconds face-on maps to 1.90 seconds down-the-line, assuming the Pi clocks agree. The trim planner applies its pre/post-roll and bounds each interval by the corresponding file duration. Android records the actual first included sample for a trim. Main Android review begins with zero offset until the user marks impacts. [Android trim planner](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/domain/SwingTrimming.kt) · [Trimmer](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/swing/AndroidMp4Trimmer.kt)

On the iOS candidate, phone polling times also bound when each launch timestamp became visible. If the Pi-derived difference conflicts with those observations, a sufficiently narrow phone interval can supply an estimate. The review player maps both positions into their common playable range and supports an impact correction. Encoder launch times come from independent system clocks. Frame presentation timestamps describe positions within a recording. Neither supplies a measured common sensor-exposure time. [iOS timing model](../ios/GolfCam-iOS/GolfCam-iOS/Models/CameraModels.swift) · [Playback mapping](../ios/GolfCam-iOS/GolfCam-iOS/ViewModels/ReviewViewModel.swift)

**Physical acceptance is open.** Build 8 observations include a timing mismatch, a working down-the-line preview and a face-on preview failure. Build 9 is the proposed correction. The acceptance procedure records the same visible transition near both ends of at least three captures, compares the signed residual before impact correction, and checks paired playback after reopening raw and trimmed clips. This separates a constant offset from accumulating drift. No completed build 9 result or frame-accuracy bound is recorded here. [Observations and acceptance procedure](../ios/Build-9-verification.md)

## Running the Pi services

Use Raspberry Pi OS with working camera support, `rpicam-vid`, MKVToolNix (`mkvmerge`), FFmpeg, MediaMTX, Python/Flask and NetworkManager. The systemd units expect the camera and provisioning scripts and their imported identity module under `/opt/golfcam`, and MediaMTX configuration under `/etc/mediamtx`. The camera service runs under the configured service account, needs recording-directory access and permission to stop/start preview. Initialize the writable recording configuration from the checked-in default and use a private, device-appropriate environment for provisioning. The setup service uses a separate environment file. [Units and install paths](../camera/systemd/) · [Recording defaults and runtime configuration](../camera/README.md) · [Factory defaults](../camera/config/default.json)

For a hardware-free check, run the Pi tests from the repository root. Android splits Compose UI and state, REST clients, paired media storage and playback. The iOS app implements the corresponding layers independently with SwiftUI, URLSession, AVFoundation and VLCKit. The simulator Codemagic job builds the app. A separate signed workflow prepares internal TestFlight distribution. The private archive contains a signed build 7 IPA. Cloud delivery, current tester access and candidate acceptance require their own records. [Android sources](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/) · [iOS implementation](../ios/GolfCam-iOS/ARCHITECTURE.md) · [Build workflows](../codemagic.yaml)
