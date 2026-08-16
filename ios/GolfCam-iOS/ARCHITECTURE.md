# Architecture

GolfCam iOS uses MVVM and keeps the same product boundaries as the Android reference without sharing or translating its code.

## Layers

- `App/` contains the SwiftUI application entry point.
- `Models/` contains REST DTOs, camera/session models, settings, and typed workflow errors.
- `Data/` owns settings/cache persistence, camera discovery, reusable HTTP transport, camera configuration, capture orchestration, download validation, the local capture bank, and Photos export.
- `ViewModels/` owns the main state machine and independent dual-player review state.
- `Views/` contains feature screens grouped into Capture (including RTSP alignment), Review (including annotations), Settings, Bank, and reusable Components.
- `Resources/` contains the Info.plist and asset catalog.
- `GolfCam-iOSTests/` contains deterministic model, subnet, settings, and storage tests.

## State and task ownership

`AppViewModel` owns exactly one discovery task and one capture task. Repeated Scan or Record actions are ignored while the corresponding task exists. Capture progress moves through preparing, recording, processing, downloading, and review. Cancellation tears down countdown and network child tasks.

`RestCameraRepository` is an actor, providing a second duplicate-capture guard. Both camera operations use structured concurrency. The poll loop awaits both statuses before its next iteration and is cancelled as soon as both are ready or an error/timeout occurs.

`CameraDiscovery` is also an actor. It checks cached and manual URLs before scanning, scans in fixed-size batches, and stops after both roles are identified. Manual settings and discovered cache are persisted under separate keys.

## Video ownership

Downloads use `URLSession.download(for:)`, so response and temporary-file lifecycle remain owned by URLSession. Each camera has at most one active download. A retry always removes the previous `.part`; only transient `URLError` values retry. Finished files are moved to `face.mp4` and `dtl.mp4` and passed to two separate `AVPlayer` objects.

The player surface alone receives the 90° clockwise transform and zoom. Sliders, impact markers, maximise controls, and all other gestures remain in the normal SwiftUI coordinate space.

## Android isolation

The iOS project is rooted entirely under `/ios`. It has no Gradle references, no dependency on the Android module, and no build phase that reads or writes the Android directory.
