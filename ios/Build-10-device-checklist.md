# GolfCam Build 10 physical acceptance

> Historical engineering record. Commit IDs and CI details refer to the private development graph. The release copy uses example addresses and an inactive workflow template. Follow the [current test notes](../docs/validation.md) for results on the sanitised source.

**Pending.** Record the iPhone model, iOS version, candidate revision, archive build number, both camera identities, network topology and date. Keep staging and distribution separate. Start the hardware checks only after approval for the [camera update](../camera/deploy/preview-transition.md). Stop at the first failed condition and retain the logs.

## Before recording

- [ ] On a Mac, run **Product → Test** with the shared GolfCam-iOS scheme on an installed iPhone simulator. Check the VideoToolbox test, actual H.264 export and frame contents, unreadable-export cleanup and the small-phone layout. Install the reviewed candidate on a physical iPhone.
- [ ] Use the existing personal hotspot with both Pis and the app phone. Allow Local Network access. Verify the REST roles and addresses on this network. The example Face-On address is `192.0.2.21` and DTL is `192.0.2.22`. Rescan if the leases change. Keep the hotspot awake. Record whether the app runs on the hotspot host or a separate client.
- [ ] On both cameras, check the deployed script hash, `golfcam.service` user, successful permission checks and the 60-frame TCP baseline from the deployment guide. Close external players before testing. Never leave an FFmpeg reader running during the transition.
- [ ] For each capture, save the two final status responses before the next start. Record `recordingStartedAt`, `firstFrameCapturedAt`, `recordingFinishedAt`, `previewError`, file sizes and the app's applied offset. An absent first-frame pair should select launch fallback or unavailable timing.

## Visible preview and controls

- [ ] Open Alignment from a cold start. Keep **both moving scenes visible for 90 seconds**. Cover one lens at a time to verify roles. Move a club across both images. A green label or a decoded frame count alone cannot pass this check.
- [ ] Open each camera’s **… → Connection details**. Record the engine, attempt, connected path, negotiation stage, channel pair, packet count, byte count, decoded and displayed counters, image size and rotation. Note any fallback. Reopen after 10 seconds and confirm continued motion. Confirm TCP transport in the paired server logs.
- [ ] Pause Face-On for 15 seconds while DTL keeps moving. Resume Face-On and repeat in reverse. Try **Pause both**, **Resume both**, and **Retry this camera** on just one live channel. Confirm no duplicate readers or interruption to the other side.
- [ ] Try 0°, 90°, 180° and 270° for each side in Settings. Test portrait and landscape. Toggle guides, check clipping and verify the guides fit the displayed image and circles stay round.
- [ ] Background and foreground the app. Check both streams release and resume. Test a brief loss of the app phone’s Wi-Fi while idle, then rejoin. Record time to first image, stall behavior, reconnect attempts and actionable failure details. Never interrupt networking during recording.

## Ownership and repeatability

- [ ] With both scenes moving, select **Ready to record**, then press **Record swing** immediately on return. Repeat using **Back** and with one feed paused. Do not add a manual wait.
- [ ] Confirm the last readers close and the preview unit reaches **inactive/dead** with MainPID 0 before camera acquisition. Verify a single recorder per Pi, an advancing elapsed timer, `recordingActive: true` on both and no authentication, resource-busy or pipeline errors. Record through a swing and three distinct visible light pulses near the start, middle and end.
- [ ] Press Stop once. Confirm processing, both files ready, no preview error, both MP4 downloads, intact originals and no partial files. Confirm both services are active and reopen Alignment. Both previews must visibly move again.
- [ ] Repeat at least **five full cycles**. Record launch and restore latency and any duplicate sessions or resource errors per cycle. Check the journal for unexpected interleaved frames. Correlate each with the specific reader and SETUP, PLAY or TEARDOWN phase.
- [ ] On Android, repeat concurrent previews, independent pause/resume, rotation, exit, recording, stop, processing, download and reopening. Check the original launch timestamp remains readable. Close the iOS viewer first.

## Synchronisation and saved video

- [ ] Before any manual correction, open **Review controls → Synchronization**. Confirm both offsets, the selected automatic source, media origins and the applied DTL seek offset. For first-frame pairs, check the phone launch range has no effect. The device clocks remain unverified.
- [ ] Independently locate each visible pulse using actual sample times. Compute `DTL event − (Face-On event + applied offset)`. Record the signed residual in milliseconds and the local sample interval for each camera. Target approximately one captured frame or less at each event, using the slower local interval. Investigate any outlier or growing drift. A mean alone cannot establish acceptance.
- [ ] Test linked seeks from both sliders, independent seeks, forward/backward stepping, restart and 0.25×, 0.5× and 1×. Check candidate looping, a trimmed swing and raw playback of the same event. Reopen both from Video Bank and verify offsets again.
- [ ] Mark impacts manually, save the correction, switch sources, reopen and restore automatic timing. Recheck a legacy recording and a pair without timing metadata.

## Evidence to retain

For each failed attempt capture the time, camera role, screenshot of connection details, stage, iOS console and corresponding service logs. Run these read-only commands on the respective Pi after approval.

```sh
systemctl show golfcam.service -p User -p ActiveState
systemctl show mediamtx.service -p MainPID -p ActiveState -p SubState -p KillMode
curl -fsS http://127.0.0.1:8080/status
pgrep -a -x rpicam-vid || true
sudo journalctl -u golfcam.service -u mediamtx.service --since '15 minutes ago' --no-pager -o short-iso-precise
```

| Cycle | Preview engines and first image times | Release and acquisition | Both downloads and previews restored | Early / middle / late residuals | Result |
| --- | --- | --- | --- | --- | --- |
| 1 | | | | | |
| 2 | | | | | |
| 3 | | | | | |
| 4 | | | | | |
| 5 | | | | | |
