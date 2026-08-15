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

The Android app will eventually edit these settings through `PUT /config`.
Authentication has not been implemented yet, so this endpoint is currently
intended only for use on a trusted local network.

`CAMERA_ROLE` remains device-specific and is supplied through the device's
environment file (see `config/golfcam.env.example`). Actual Wi-Fi credentials,
device secrets, and populated production environment files must never be
committed to the repository.

Run the configuration tests from the repository root with:

```text
python -m unittest discover -s camera/tests -v
```
