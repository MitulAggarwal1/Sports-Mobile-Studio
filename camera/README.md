# Raspberry Pi camera service

`src/app.py` is the Raspberry Pi REST service that records camera video and
serves the resulting files to clients.

The repository and factory-default recording settings are stored in
`config/default.json`. On a deployed camera, copy those defaults to the
writable runtime configuration at `/var/lib/golfcam/config.json` and set
`GOLFCAM_CONFIG` to that path. If the environment variable is absent, the
service retains its `/etc/golfcam/default.json` fallback. The runtime
configuration's parent directory must already exist.

`GET /config` returns the effective configuration. `PUT /config` accepts a
complete configuration document, validates it, and persists it atomically.
Valid changes take effect on the next recording without restarting the
service. Invalid updates are rejected without changing the file or effective
configuration, and settings cannot be changed while the camera is recording
or processing.

The [Android camera configuration client](../GolfCam_Android_MVP/app/src/main/java/com/golfcam/app/data/CameraConfigRepository.kt)
reads and updates these settings. The prototype uses unauthenticated HTTP on a trusted local network.

`GET /device` returns the canonical non-secret identity from
`/var/lib/golfcam/device.json`. `PUT /device/role` accepts only `face`, `dtl`, or
`null`, rejects updates while recording/processing, and atomically updates only
the role while preserving `deviceId`, `hardwareRevision`, and `setupSsid`.
`CAMERA_ROLE` is now only a compatibility fallback when the canonical role is
unassigned or the identity file is unavailable. Actual Wi-Fi credentials,
device secrets, and populated production environment files must never be
committed to the repository.

Run the host-side camera and provisioning tests from the repository root with Flask, pytest,
NumPy, OpenCV and the FFmpeg executable available.

```text
python -m pytest -q camera/tests
```

## Recording availability

`GET /latest` returns both `available` and `latestAvailable`. A completed file produces HTTP 200 and the download path. An absent file produces HTTP 404 and both flags are false. On HTTP 200, the phone clients prefer the current field, fall back to the legacy field and treat two missing fields as unavailable. The usual paired capture path polls `GET /status` before `GET /download/latest`.

[Per-camera setup](PROVISIONING.md) · [Service configuration](config/default.json)

## Manual recording API

`POST /record/start` begins an indefinite recording using the configured full
capture quality. A second start while recording or processing returns HTTP 409.
`POST /record/stop` requests finalization; calling it while idle is harmless.
`GET /status` exposes `recording`, `processing`, `ready`, and `error` states plus
recording start/finish timestamps. A 30-minute safety limit stops an abandoned
manual recording. The legacy `POST /record` route remains available only for
callers that explicitly provide `durationMs`; it has no default duration.

`recordingStartedAt` still identifies encoder launch. A ready response can
also contain `firstFrameCapturedAt` in Unix seconds on the camera's clock.
The worker validates libcamera's `FrameWallClock` values against the saved
presentation timestamps before publishing the first frame. Missing or invalid
metadata leaves this field null. A new recording clears the previous value.
The check does not measure clock agreement between cameras.

The [Build 10 preview handoff](deploy/preview-transition.md) requires the
reviewed polkit rule and systemd drop-in. Keep Flask running as `golf`.
The worker waits for MediaMTX to stop before launching `rpicam-vid`, then
restores the RTSP listener before publishing the terminal state. The optional
`recordingActive` flag indicates encoder output during recording. Check
`previewError` separately from the recording state. If only restoration
fails, the completed pair remains available for download.

## Post-recording swing detector (Milestone 1)

The isolated `src/swing_detection` module analyzes a downscaled, sampled copy
of a completed recording in memory. It does not modify recordings or connect to
the recording endpoint. FFmpeg is the default backend and performs sampling,
scaling, and grayscale conversion before frames reach Python. OpenCV remains an
explicit reference backend. Runtime dependencies are FFmpeg and OpenCV
(`ffmpeg` and `python3-opencv` on Raspberry Pi OS).

From the `camera/src` directory, analyze a recording and print JSON only:

```text
python3 -m swing_detection /home/golf/recordings/latest.mp4
```

Use `--backend opencv` explicitly to select the slower reference backend. A
missing or failed FFmpeg executable is reported as an error; the detector never
silently changes backend.

Use `--help` for analysis resolution/rate, ROI, smoothing, pixel-change,
motion, duration, merge-gap, score-normalization, and debug-output options.
`--roi 0.2,0.1,0.5,0.85` supplies normalized `x,y,width,height`. Supplying
`--debug-output-dir DIR` writes motion score CSV/JSON and the complete analysis
JSON; source video is always opened read-only.
