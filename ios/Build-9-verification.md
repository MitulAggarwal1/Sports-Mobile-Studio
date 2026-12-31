# Build 9 candidate verification

> Historical engineering record. Commit IDs and CI details refer to the private development graph. The release copy uses example addresses and an inactive workflow template. Follow the [current test notes](../docs/validation.md) for results on the sanitised source.

## What the code and Build 8 observations establish

| Path | Evidence |
| --- | --- |
| Early Android capture | The SSH implementation at `c446dd0` started the two encoders concurrently. The original review at `32c141d` applied an offset after impact marking. Neither path measured an absolute first-frame time. |
| Android REST capture | `RestCameraRepository.kt` reads the completed cameras’ `recordingStartedAt` values. The bank saves them. The trim planner and candidate player map through a common clock, and the Android MP4 trimmer probes the first included source sample. The main Android review screen starts with a zero offset until impacts are applied. |
| Pi API | The worker stops MediaMTX, clears an abandoned encoder and waits before recording. It samples Unix time immediately before launching `rpicam-vid`. A recording state can be visible before that timestamp is populated. `recordingFinishedAt` is set on ready/error and can include conversion time. The Pi muxes camera PTS into the MP4. Neither the status nor the download supplies a common-clock sensor exposure timestamp or a clock-calibration exchange. |
| iOS Builds 7 and 8 | Both captured start timestamps during recording, wrote `timing.json`, and loaded it from Video Bank. Both ignored those timestamps in main review, sought both players to zero on restart, stepped at a fixed session FPS and started the players separately. The candidate player used the offsets, with an 80 ms drift threshold. The exporter labeled the requested cut as the actual cut. |
| Build 8 source switch | Switching reconstructs the player model with the selected session. Build 8 saves separate raw and clip origins. The common player model ignored both. The physical measurements establish a movement mismatch, but do not identify its magnitude or prove which clock or camera was late. |
| Face-On preview | The supplied DTL test confirms one working iPhone RTSP path. The FO counter showed no displayed pictures. Build 8 used that single counter to report “No video frames received.” Both roles use the discovered host, TCP port 8554, path `/preview`, and the same checked-in MediaMTX on-demand hardware H.264 settings (640 × 360, 15 fps). Separate deployed configurations, port state, logs, hardware and decoder behavior remain unverified. |
| Recording/preview contention | The Pi service stops MediaMTX before capture and starts it in the worker’s `finally` block. Its systemctl helper discards output and ignores the return code. Successful recording and download are compatible with a failed preview-service restart. Compare the two Pis before proposing any service change. |

## Interpreting candidate diagnostics

Open **Review controls → Synchronization**. A positive offset means the DTL player seeks later in its file for the same physical instant. Linked controls cover the intersection of the files. Independent controls give access to the leading and trailing footage. Review, candidate looping and clip playback use the same mapping and scheduled player start. The players share a host-clock deadline after both exact seeks finish. The DTL nominal frame interval sets the drift threshold. Local stepping uses the asset’s presentation timestamps, including irregular intervals. [Apple AVPlayer timing](https://developer.apple.com/documentation/avfoundation/avplayer/setrate(_:time:athosttime:))

**Camera launch Δ** is the signed difference between the original Pi timestamps. **Phone observation** is the range consistent with the two timestamp-publication observations on the iPhone’s monotonic clock. Polling, transport and process scheduling affect it. For this candidate, a discrepancy over 50 ms outside that range rejects the Pi difference. When the range is at most 200 ms wide, its midpoint supplies a startup estimate. A wider contradictory range leaves automatic timing unavailable. These are fallback thresholds, not measured hardware accuracy. Pre-existing captures can lack the phone observation. The **media origin Δ** also includes each clip’s first included source sample and exported first PTS. **Applied DTL seek offset** includes any saved impact correction. Missing or non-overlapping timing is flagged. Restoring automatic timing clears the capture’s manual adjustment for both sources.

In **Alignment**, open each camera’s **… → Connection details**. TCP acceptance, VLC state, observed bytes, decoded blocks and displayed pictures describe different stages. A zero counter can also mean statistics are unavailable. The app reserves Live for an advancing displayed-picture count. The software-decoder retry is a request to VLC, not confirmation of the decoder used. Each camera has up to three attempts, a 25-second initial frame budget, and a shorter stall timeout. The existing 11-second release interval still runs on leaving REST alignment. [VideoLAN media statistics](https://videolan.videolan.me/VLCKit/struct_v_l_c_media_1_1_v_l_c_media_stats.html)

## Physical iPhone acceptance

1. Use iPhone 1 as hotspot and iPhone 2 for the app. Discover the two cameras. Record each verified role, hostname and current REST/RTSP address. Open Alignment. Verify both scenes visibly move and both displayed counts advance for 30 seconds.
2. **Pause both**. Resume FO alone through its menu, then resume DTL. Repeat in reverse order. Retry FO while DTL is live. DTL should keep moving and its counter should continue. Repeat for DTL. Compare each camera’s port, bytes, decoded and displayed counts after any failure. Test background/foreground and a second alignment visit after recording.
3. Try 0°, 90°, 180° and 270° rotations, with the phone upright and sideways. Check the guide against the visible image edges on a small iPhone. Straight lines and a round object should keep their shape. Use **Ready to record**, wait for dismissal, then record and download both angles.
4. Place one light in the field of both cameras. Record a short pulse or an abrupt, visible transition near the start and near the end, and a swing between them. For a swing-clip check, include a transition inside the selected swing. Before marking impacts, compare the first changed frame in each view. Measure the residual as `DTL event time − (FO event time + applied offset)`. Use independent sliders to locate each event, then relink. Save the two FPS readings and launch, observation and applied offsets. The target is a residual within one captured frame, using the slower frame interval for a mixed-rate pair.
5. Repeat on at least three captures. Compare early and late residuals for a fixed offset versus accumulating drift. Try linked scrubs in either direction, independent scrubs, both ends of the common range, frame stepping and 0.25×/0.5×/1× playback. A matching pair of slider numbers alone cannot validate this test.
6. Select a detected swing, switch to raw and back, close the app and reopen the pair from Video Bank. Recheck the same visual event in each source. Then test an optional impact correction, reopen again, and restore automatic timing. The two original recordings must remain available.

## Commands for isolating a physical failure

Run these read-only commands **on each Pi**, in an SSH shell reached using its current address and your usual account. Use the same sequence for FO and DTL. Record baseline output, then run the journal command again immediately after the failing preview. The stream reader below temporarily opens the on-demand camera.

```sh
hostname
tr -d '\0' </proc/device-tree/model
echo
/usr/local/bin/mediamtx --version
rpicam-vid --version
systemctl is-active golfcam mediamtx
systemctl show mediamtx -p FragmentPath -p User -p ExecStart -p NRestarts
sha256sum /usr/local/bin/mediamtx /etc/mediamtx/mediamtx.yml /opt/golfcam/app.py
ss -ltn 'sport = :8554'
pgrep -a -x rpicam-vid
curl -fsS http://127.0.0.1:8080/health
curl -fsS http://127.0.0.1:8080/status
curl -fsS http://127.0.0.1:8080/config
timedatectl show -p NTPSynchronized
command -v chronyc >/dev/null && chronyc tracking
nmcli -f DEVICE,STATE,CONNECTION device status
nmcli -f NAME,UUID,TYPE,AUTOCONNECT,AUTOCONNECT-PRIORITY connection show
sudo journalctl -u mediamtx -u golfcam --since '10 minutes ago' --no-pager -o short-iso-precise
```

When the status is ready and iPhone previews are paused, run this on each Pi. A successful result must include decoded video frames. Let the reader exit before testing the phone.

```sh
timeout 35s ffmpeg -nostdin -hide_banner -loglevel info -rtsp_transport tcp \
  -i rtsp://127.0.0.1:8554/preview -map 0:v:0 -frames:v 15 -an -f null -
```

On a computer connected to **the same hotspot**, run the following in PowerShell. Enter the camera host from the current discovery screen, without the scheme or port. Run once per camera, then repeat in two terminals at the same time. End the readers before testing recording.

```powershell
$cameraHost = Read-Host 'Current camera host'
Test-NetConnection -ComputerName $cameraHost -Port 8554 -InformationLevel Quiet
$stream = "rtsp://${cameraHost}:8554/preview"
ffmpeg -nostdin -hide_banner -loglevel info -rtsp_transport tcp -timeout 15000000 -i $stream -map 0:v:0 -frames:v 15 -an -f null -
```

| Observation | What it narrows down |
| --- | --- |
| Localhost refuses TCP or MediaMTX is inactive | Check the service status and restart history on that Pi. |
| Local TCP works but local ffmpeg fails | Match the RTSP error with MediaMTX logs. Look for an unavailable on-demand source, H.264 encoder error or camera ownership conflict. |
| Local frames decode, hotspot client fails | Check the current address and port, reachability, client isolation and RTSP response on that path. |
| Both external streams decode concurrently, only iPhone FO fails | Compare iPhone startup orders, REST identity, transport probe and VLC stages. Input without decoded frames points toward stream format, decoder or missing keyframes. Decoded blocks without displayed pictures narrows the investigation to video output, drawable or statistics. |
| Both iPhone counts advance but one panel stays black | Compare visible footage from another client. Check the iPhone drawable and the camera image itself. A counter cannot distinguish a rendered black image from the intended scene. |

After a fresh capture, before the next recording overwrites the Pi’s latest files, inspect timing on both Pis.

```sh
curl -fsS http://127.0.0.1:8080/status
head -n 6 /home/golf/recordings/latest.pts
ffprobe -v error -select_streams v:0 -show_entries stream=start_time,avg_frame_rate,r_frame_rate,time_base,duration -of default=nw=1 /home/golf/recordings/latest.mp4
ffprobe -v error -select_streams v:0 -read_intervals '%+#8' -show_entries packet=pts_time,duration_time -of csv=p=0 /home/golf/recordings/latest.mp4
```

Retain signed residuals, screenshots of both diagnostics and the matching service log times. An NTP synchronization flag and file-relative PTS establish neither the inter-Pi clock error at capture nor the first sensor exposure time.

## Wi-Fi provisioning

`camera/src/provision.py` identifies its managed profile by a hash of the SSID. Every create **and update** sets autoconnect priority 100. An externally adjusted priority on that managed profile is overwritten on reprovisioning. A managed home profile at 100 also outranks a separately configured hotspot at 20. The physical list alone cannot identify who created a particular profile. Recovery sorts eligible profiles by descending priority, but first accepts an active managed-client connection. NetworkManager chooses among eligible profiles on association. An existing home association can persist after the hotspot appears. [NetworkManager connection settings](https://networkmanager.dev/docs/api/latest/settings-connection.html)

For a future approved provisioning change, identify the preferred sports network by its selected profile UUID and persist that preference. Use 200 for that profile on this installation, preserve explicit priorities on unrelated profiles, and keep home Wi-Fi eligible at a lower priority. Reapply the saved preference when updating a managed profile. Offer an explicit switch to the preferred network while idle for a late-arriving hotspot. Preserve the existing setup AP workflow and its recovery path. Validate hotspot-present boot, home-only boot, late hotspot availability, reprovisioning and setup exit on both Pis before deployment.

## Apple validation before distribution

In Xcode, select the shared **GolfCam-iOS** scheme and an installed iPhone simulator, then **Product → Test**. For the equivalent shell command, run from `ios/GolfCam-iOS` on a Mac with the pinned package available.

```sh
xcrun simctl list devices available
printf 'iPhone simulator UDID: '
read -r simulator_id
xcodebuild test -project GolfCam-iOS.xcodeproj -scheme GolfCam-iOS \
  -destination "platform=iOS Simulator,id=$simulator_id" \
  -onlyUsePackageVersionsFromResolvedFile CODE_SIGNING_ALLOWED=NO
```

The simulator Codemagic workflow builds the app. The explicit test action above runs the XCTest target, including the real AVFoundation synthetic-video export and layout checks. The local candidate is intended for a separately approved build and the existing build-number availability check.

## Candidate test record and files

| Environment | Result |
| --- | --- |
| Windows Swift 5.8.1, portable XCTest harness | 26 debug tests passed. Camera HTTP, network discovery and preview players used test doubles. Two review tests used a mock AVPlayer. The 24-test optimized subset also passed on repeated runs. These suites overlap. |
| Windows mock transport check | Exercised the review model with irregular frame timestamps, a shared scheduled host time and an injected DTL drift. Verified independent seeks, manual correction and reset. |
| Windows Android Gradle | 264 unit tests passed in `:app:testDebugUnitTest`. |
| Windows Python | 109 camera/service tests and 10 subtests passed. All 30 swing-verifier tests passed, including ONNX export/inference. |
| Apple frameworks | All 38 Swift files passed syntax parsing. An Xcode SDK build and the full 29-test iOS target remain pending. The synthetic H.264 export/content check, unreadable-export cleanup and small-screen SwiftUI layout require Apple frameworks. |
| Physical equipment | Build 8 observations came from the tester. The development host could not resolve either Pi hostname. Candidate acceptance requires the two iPhones and both cameras. |

The candidate changes these files under `ios/`.

| Area | Files |
| --- | --- |
| Capture and persistence | `Models/CameraModels.swift`, `Data/RestCameraRepository.swift`, `Data/CaptureBank.swift` |
| Trimming and review | `Data/SwingTrimming.swift`, `ViewModels/AppViewModel.swift`, `ViewModels/ReviewViewModel.swift`, `Views/Capture/PostStopSwingView.swift`, `Views/Review/ReviewView.swift` |
| Live alignment | `Data/PreviewConnection.swift`, `Views/Capture/CameraAlignmentView.swift` |
| XCTest | `DiscoveryTests.swift`, `ModelAndBankTests.swift`, `PreviewConnectionTests.swift`, `ReviewLayoutTests.swift` |
| Physical verification | `Build-9-verification.md` |
