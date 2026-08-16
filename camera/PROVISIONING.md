# GolfCam Wi-Fi provisioning

Wi-Fi provisioning is a separate process from the recording API. `src/app.py`,
the H264/PTS/mkvmerge/ffmpeg pipeline, and MediaMTX are not part of this service.

## State machine

```text
boot -> wait for NetworkManager -> grace period
  | normal wlan0 association                 -> dormant (no AP/API)
  ` no usable association, camera not busy   -> setup AP + API
       -> credentials_received (HTTP 202 is returned)
       -> wait until camera is not recording/processing
       -> connecting (AP down, managed client profile up)
          | joined requested Wi-Fi -> connected (setup address/API unreachable)
          ` timed out/failed       -> connection_failed -> setup AP + API
```

Internet access is never probed. A normal connection is usable when
NetworkManager reports `wlan0` state 100 (connected) on any active connection
other than the reserved `golfcam-setup` profile. The boot grace period defaults
to 45 seconds. Before every AP/client transition, the service reads the existing
recording API's local `/status` endpoint and waits while it reports `busy`,
`recording`, or `processing`.

## Device identity

The persistent identity lives at `/var/lib/golfcam/device.json` (mode 0600) and
contains `deviceId`, `hardwareRevision`, nullable `role`, and `setupSsid`. It is
created once during installation, never silently during service startup:

```bash
sudo python3 /opt/golfcam/camera/src/provision.py --init-device-id GC-A7F2
# Or omit GC-A7F2 to generate one once and print it for factory records.
```

The command refuses to replace an existing identity. Device identity is not an
IP address. A factory-reset implementation can later deliberately remove and
recreate this file (according to the product's identity-retention policy),
remove only GolfCam-managed Wi-Fi profiles, and restart this unit. No physical
reset GPIO behavior is implemented yet.

## NetworkManager behavior

The service uses `nm-online` and `nmcli`; NetworkManager remains the sole owner
of `wlan0`.

- Setup uses the reserved connection name `golfcam-setup`, Wi-Fi AP mode,
  `ipv4.method shared`, address `192.168.4.1/24`, and disabled IPv6.
- The SSID is `GolfCam-Setup-<deviceId suffix>`.
- The setup profile has autoconnect disabled and WPA2-PSK configured from the
  protected service environment.
- Customer profiles created by GolfCam are named
  `golfcam-wifi-<first 12 hex characters of SHA-256(SSID)>`. They use
  infrastructure mode, DHCP, autoconnect, and priority 100.
- Entering setup never runs `nmcli connection delete` and never changes or
  removes unrelated saved profiles.
- Provisioning brings down only `golfcam-setup`, then brings up only the
  GolfCam-managed target profile with a bounded timeout. Failure brings the
  same setup profile back up.

NetworkManager shared mode supplies DHCP/DNS/NAT services. The explicit
`192.168.4.1/24` address makes the Pi API deterministic at
`http://192.168.4.1:8090`; the normal camera API remains on port 8080.

## Provisioning API

The HTTP server is bound to the setup address and is started only after the AP
is active:

- `GET /provision/status` returns identity, state, target SSID, and any last
  connection error.
- `GET /provision/networks` returns deduplicated, non-blank scan results with
  SSID, signal, security, and in-use metadata.
- `POST /provision/wifi` accepts `{"ssid":"…","password":"…"}` and responds
  with HTTP 202 before the delayed AP teardown.

Passwords are passed directly to NetworkManager because it must retain the
credential for autoconnect. They are not logged, returned by the API, or stored
in `device.json`. Invalid SSIDs and passwords are rejected. After a failed join,
the phone can reconnect to the restored AP and `/provision/status` reports the
failure.

## Installation and development credentials

Install `systemd/golfcam-provision.service`, copy
`config/provision.env.example` to `/etc/golfcam/provision.env`, set mode 0600,
replace its placeholder password, initialize identity once, then enable the
unit. Do not commit the resulting environment file. The example contains no
working product credential.

For Android development, pass the same temporary value without committing it:

```properties
# ~/.gradle/gradle.properties
GOLFCAM_SETUP_PASSWORD=your-development-only-value
```

The app also exposes an in-memory setup-password field for development. Neither
the setup nor customer password is persisted by the app.

Production still requires per-device credentials injected during manufacturing,
QR/authenticated pairing, secret rotation/revocation, API authentication,
transport protection appropriate to the isolated setup link, and a defined
factory-reset identity policy. Those security features are intentionally not
implemented in this MVP.

## Tests and physical validation

Run `python -m pytest camera/tests` and `python -m py_compile
camera/src/provision.py`. Unit tests use fake command/network boundaries and do
not require NetworkManager or a Pi.

Before deployment, validate on a spare Pi: NetworkManager shared-mode support
and DHCP, the exact `wlan0` state output, WPA2 association across supported
phones, Android permission/vendor dialogs, AP-to-client handoff, wrong-password
recovery, boot timing, power-loss recovery during profile creation, coexistence
with a real recording, and rediscovery on representative customer routers.
