# GolfCam Android MVP

Landscape-first Android controller and dual-video review app for two GolfCam
Raspberry Pi cameras.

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
