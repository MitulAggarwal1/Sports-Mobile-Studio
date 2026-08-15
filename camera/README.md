# Raspberry Pi camera service

`src/app.py` is the Raspberry Pi REST service that records camera video and
serves the resulting files to clients.

Tunable recording settings are stored in `config/default.json`. The intended
deployed location is `/etc/golfcam/default.json`; set the `GOLFCAM_CONFIG`
environment variable to use a different absolute path. The service validates
and loads this file at startup, so an absent or invalid configuration prevents
the service from starting with an explicit error.

`CAMERA_ROLE` remains device-specific and is supplied through the device's
environment file (see `config/golfcam.env.example`). Actual Wi-Fi credentials,
device secrets, and populated production environment files must never be
committed to the repository.

Run the configuration tests from the repository root with:

```text
python -m unittest discover -s camera/tests -v
```
