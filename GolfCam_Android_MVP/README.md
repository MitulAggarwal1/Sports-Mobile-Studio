# GolfCam Android MVP

Native, landscape-first Android MVP for the GolfCam commercial dual-camera system.

## Included
- Kotlin + Jetpack Compose + Material 3
- Landscape-first interface
- Camera readiness screen using a demo repository
- Synchronized 10-second capture flow with transfer state
- Dual Media3 ExoPlayer review screen
- Independent seeking and frame stepping
- Playback speed controls
- Manual impact sync data model
- Retrofit interface matching the future camera REST API

## Open and run
1. Extract this folder.
2. Open the folder in Android Studio.
3. Allow Gradle sync to complete.
4. Run on an Android emulator or physical Android device.

The current repository is `DemoCameraRepository`, so the app can be tested before the Pi REST service exists.

## Current hardware boundary
The supplied Raspberry Pi V1 still exposes SSH only. This app deliberately uses
`DemoCameraRepository` until the camera REST firmware contract is implemented; an
unused Retrofit contract documents the intended boundary without embedding SSH or
PowerShell into the mobile product.

The next implementation step is `NsdCameraDiscovery` for `_golfcam._tcp` and a
`RestCameraRepository`. Camera firmware should advertise its role in mDNS TXT records and implement:
- `GET /status`
- `POST /record`
- `GET /latest`
- `GET /download/latest`

## Intended monorepo location
`GolfCam/Android/`
