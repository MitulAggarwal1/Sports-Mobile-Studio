# GolfCam Android MVP

Landscape-first Android controller and dual-video review app for two GolfCam
Raspberry Pi cameras.

## Add GolfCam provisioning

The main camera screen includes **Add GolfCam System**. It provisions Camera 1
and Camera 2 sequentially, persists each canonical `deviceId` immediately, then
assigns exactly one Face-On and one Down-the-Line role. Setup resumes from the
persisted member after an app restart and rejects selecting the same device
twice.

The app requests the Android Wi-Fi scan/connect permission, finds
`GolfCam-Setup-*` networks, and connects using `WifiNetworkSpecifier` on Android
10+ (with the platform's legacy configured-network API on Android 8–9). The
process is temporarily bound to that local-only network, calls the independent
provisioning API at `http://192.168.4.1:8090`, shows the Pi's pre-AP cached SSID
scan, and submits the selected SSID/password. Because a Pi Zero W cannot be
assumed to scan safely while its only radio is hosting the setup AP, the list is
labeled as potentially incomplete and the user can always enter an SSID
manually (secured or open). It never opens system Wi-Fi settings and never logs
or persists the customer password.

After the Pi's HTTP 202 response, Android releases the setup network so the
phone returns to its prior Wi-Fi, waits for a normal Wi-Fi default network, then
retries the existing port-8080 REST camera discovery with bounded backoff for up
to 52 seconds after release (56 seconds including AP teardown). HTTP 202 means
the credentials were accepted and the camera is transitioning; a rediscovery
timeout does not imply that the Wi-Fi password was wrong. The timeout screen can
retry discovery without resending credentials or restart setup explicitly.

After both cameras join home Wi-Fi, Android discovers `GET /device`, matches
cameras by persistent `deviceId`, and treats hostname/IP as replaceable network
hints. Role confirmation calls `PUT /device/role` on both cameras, persists the
pair and current URLs in DataStore, verifies both identities are online/ready,
and updates the existing Face-On/DTL REST settings used by recording, Camera
Setup, and Camera Alignment. No Wi-Fi password is stored with membership.

For the development MVP, the temporary setup WPA2 credential is defined once in
`development-provisioning.properties`. Debug builds inject it automatically and
the Add GolfCam UI does not ask the customer for it. Keep that value synchronized
with `GOLFCAM_SETUP_PASSWORD` in `/etc/golfcam/provision.env` on development Pis.

```properties
# development-provisioning.properties
GOLFCAM_SETUP_PASSWORD=<development-only-value>
```

Release builds explicitly disable and omit this shared development credential.
Before production, per-device QR/pairing secrets must replace it.

## Architecture

`Compose UI → MainViewModel → CameraRepository → DemoCameraRepository | RestCameraRepository`

The UI and review player only depend on `CameraRepository`. Real-camera mode uses
Retrofit and OkHttp; it does not use SSH, SFTP, private keys, host fingerprints,
or hostname discovery.

## Running the app

1. Open this existing project in Android Studio and let Gradle sync.
2. Use an emulator with **Demo** mode, which keeps the original sample-video flow.
3. Use a physical phone on the cameras' Wi-Fi for **Real cameras over REST**.
4. In Settings, edit the Face-On and DTL base URLs if the Pi addresses changed.
5. Tap each camera's test button or **Test both REST cameras**.
6. Save settings. Record becomes available only when `/health` succeeds and
   `/status` reports the expected role without an error for both cameras.

The editable defaults are:

- Face-On: `http://192.0.2.11:8080`
- Down-the-Line: `http://192.0.2.12:8080`

## Camera alignment preview

The **Align Cameras** action opens a dedicated two-camera alignment screen before
recording. Port `8080` remains the REST recording, status, download and discovery
API. Live alignment uses the H.264 RTSP stream published by MediaMTX on each Pi:

`rtsp://<camera-ip>:8554/preview`

AndroidX Media3 ExoPlayer opens one independent player per camera and forces RTP
over TCP. The players use low live-buffer settings, have no playback controls or
audio, and never save preview data. This is an RTSP stream, not MJPEG, repeated
JPEG snapshots, or `/preview/frame` polling.

The preview URL is derived from the active configured or discovered control URL
by safely replacing the scheme with `rtsp`, port with `8554`, and path with
`/preview`. Query parameters and fragments are removed. The port-8080 settings
remain the source of truth, and discovery continues to scan only port `8080`.
Preview rotation is
display-only and can be selected independently for Face-On and DTL in Settings
(`0°`, `90°`, `180°` or `270°`). Both default to the same 90° clockwise visual
orientation used by review.

With the current example addresses, the requests are:

```text
Face control:  http://192.0.2.11:8080
Face preview:  rtsp://192.0.2.11:8554/preview
DTL control:   http://192.0.2.12:8080
DTL preview:   rtsp://192.0.2.12:8554/preview
```

These are editable defaults, not permanent preview addresses. To test on the
real cameras, connect the phone to the same Wi-Fi, use **Scan**, open **Align
Cameras**, confirm both cards show **LIVE**, then choose **Ready to Record**. The
app stops and releases both ExoPlayers, closes both RTSP sessions, and allows the
Pi camera resources to settle before the existing `POST /record` workflow starts.
A default MediaMTX `sourceOnDemand` RPI source remains alive for 10 seconds after
the final RTSP reader disconnects. The alignment screen therefore shows
**Releasing cameras...** and waits 11 seconds before returning to Capture. This
ensures the first recording request cannot race the Pi's preview shutdown.
A short, bounded retry is
used only if a camera still reports HTTP 409 `camera_busy` during that handoff.
If the Pi accepts recording but later reports a libcamera/V4L2
`Device or resource busy` error, Android resets both camera workflows, waits for
the preview publisher to relinquish the sensors, and retries the dual-camera
start once. Scan also clears this exact stale error through the existing
`POST /reset` endpoint; unrelated camera errors are never reset automatically.

Demo mode loops the existing sample video independently in both alignment players
and never connects to a real RTSP camera.

The prototype cleartext policy permits HTTP only for those two known local
camera addresses. HTTPS remains available for other edited URLs. If the cameras
move to different HTTP addresses, update the two domains in
`app/src/main/res/xml/network_security_config.xml` as well as the in-app URLs.
Release-wide cleartext traffic remains disabled.

## REST camera contract

Both cameras must expose:

- `GET /health`
- `GET /status`
- `POST /record`
- `GET /latest`
- `GET /download/latest`
- `POST /reset`

The Face-On camera must return role `face`; DTL must return `dtl`.

Record sends `POST /record` concurrently to both cameras with:

```json
{"durationMs": 10000}
```

Both responses must be HTTP 202 with `accepted=true`. The app then polls both
status endpoints every 750 ms for up to 45 seconds. A camera error stops the
flow and is shown without opening review. When both cameras report `state=ready`
and `latestAvailable=true`, both MP4s download concurrently.

Downloads use OkHttp streaming and are written to `.part` files. A transient
failure is retried three times after 1, 2, and 4 seconds; the partial file is
deleted before every retry. A declared `Content-Length` below 100,000 bytes or a
downloaded file below 100,000 bytes is rejected. Valid captures are atomically
promoted to app-private storage:

```text
files/captures/<capture-id>/face.mp4
files/captures/<capture-id>/dtl.mp4
```

Those local file URIs are passed to the existing dual-review screen. Real REST
mode never falls back to internet sample videos.

## Camera API checks

From a computer on the same network, these commands are useful before testing
the Android app:

```powershell
Invoke-RestMethod http://192.0.2.11:8080/health
Invoke-RestMethod http://192.0.2.11:8080/status
Invoke-RestMethod http://192.0.2.12:8080/health
Invoke-RestMethod http://192.0.2.12:8080/status
```

If Android cannot connect, verify that the phone and Pis share the same Wi-Fi,
the API listens on all interfaces at port 8080, and client isolation is disabled.
An emulator often cannot route directly to the physical camera subnet.

## Verification

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:lintDebug
```

Unit tests use fake REST clients and cover readiness, offline cameras, rejected
recording, camera errors, concurrent downloads, undersized files, the fixed
10-second request, and polling timeout. They do not require physical cameras.
