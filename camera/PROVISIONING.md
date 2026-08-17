# GolfCam Wi-Fi provisioning

GolfCam uses a deliberately simple prototype provisioning flow. Each camera has
a durable device identity and a setup SSID, while every current prototype uses
the same protected WPA2 setup password. There is no QR, pairing-secret, HMAC,
authenticated action-marker, or customer factory-reset protocol in this build.

## Installed components

Install these repository files on each Pi:

- `src/provision.py` as `/opt/golfcam/provision.py`
- `src/device_identity.py` as `/opt/golfcam/device_identity.py`
- `systemd/golfcam-provision.service` as
  `/etc/systemd/system/golfcam-provision.service`
- `config/provision.env.example` as `/etc/golfcam/provision.env`, after setting
  its protected values

The implementation launches dedicated `hostapd` and `dnsmasq` children. It does
not enable the distribution dnsmasq service or modify `/etc/dnsmasq.conf`.

## Device identity and setup network

Identity is stored in `/var/lib/golfcam/device.json` and is never silently
replaced. Initialize it once during manufacturing or prototype setup:

```bash
sudo install -d -o golf -g golf -m 0700 /var/lib/golfcam
sudo python3 /opt/golfcam/provision.py \
  --init-device-id GC-A001 \
  --identity-path /var/lib/golfcam/device.json
```

Use `GC-A002` on the second camera. The corresponding setup SSIDs are
`GolfCam-Setup-A001` and `GolfCam-Setup-A002`.

## Shared setup credential

`/etc/golfcam/provision.env` must contain the current shared prototype
credential:

```text
GOLFCAM_SETUP_PASSWORD=
```

Protect that environment file with root ownership and mode 0600. The Android
build obtains the same value from `development-provisioning.properties`; keep
the two locations synchronized. Neither side logs or displays the setup
password, and the Android app never asks the customer to type it.

## Normal boot behavior

The provisioning service waits for NetworkManager. If `wlan0` already has a
usable normal Wi-Fi connection, it exits dormant without changing profiles or
radio ownership. If no saved network becomes usable during the grace period,
it enters setup mode:

1. Cache the visible customer Wi-Fi list.
2. Respect recording/processing busy protection.
3. Move `wlan0` from NetworkManager to the dedicated hostapd AP.
4. Assign `192.168.4.1/24`.
5. Start the dedicated dnsmasq child.
6. Serve provisioning only at `http://192.168.4.1:8090`.

The normal camera REST API remains `http://<home-IP>:8080`. A home-network IP
must never be combined with provisioning port 8090.

## Provisioning API

The setup-network API exposes:

- `GET /provision/status`
- `GET /provision/networks`
- `POST /provision/wifi`

An accepted POST returns HTTP 202 before AP teardown. The camera stops the AP,
returns `wlan0` to NetworkManager, creates/updates its GolfCam-owned Wi-Fi
profile, joins the selected network, and becomes discoverable on port 8080.
Customer Wi-Fi passwords are transient and are not logged.

## Process and NetworkManager recovery

`provision.py` owns hostapd and dnsmasq as process groups. Linux parent-death
signalling is applied to each child so an unexpected parent death cannot leave
an orphaned setup AP without a live port-8090 API. Normal exit, exceptions,
SIGTERM, and SIGINT all run the same cleanup:

1. Stop hostapd and dnsmasq.
2. Remove `192.168.4.1/24` and stale client addresses/routes.
3. Remove private runtime configuration, PID, socket, and lease files.
4. Bring `wlan0` up in managed/client mode.
5. Wait for NetworkManager/wpa_supplicant to reacquire the interface.
6. Try eligible saved autoconnect profiles in priority order.
7. Verify an actual normal Wi-Fi association, with a bounded second recovery
   attempt before returning failure.

The systemd unit uses `KillMode=control-group` and an `ExecStopPost` cleanup-only
safety net for hard stops. No AP should remain visible without a live parent API.

The dedicated dnsmasq lease path is
`/run/golfcam-provision/dnsmasq.leases`. All temporary hostapd/dnsmasq state
lives under the mode-0700 `RuntimeDirectory=golfcam-provision`. The service
retains `ProtectSystem=strict`; it does not make `/var/lib/misc` writable.

## Android Add GolfCam flow

Add GolfCam scans nearby Wi-Fi networks and shows only `GolfCam-Setup-*` SSIDs.
The user selects a camera, Android connects with the shared setup credential,
verifies `/provision/status`, shows the camera's cached customer Wi-Fi list, and
submits the selected SSID/password. After HTTP 202 Android releases the setup
network binding, waits for its normal network, and performs bounded rediscovery.

Once Camera 1 is stored, the flow repeats for Camera 2 and excludes the already
added device. The existing two-camera membership and Face-On/Down-the-Line role
assignment remain unchanged.

## Change Wi-Fi

Change Wi-Fi uses the same setup-network flow. The user first puts the selected
physical camera into setup mode, then chooses **Settings > GolfCam System >
Manage Camera > Change Wi-Fi**. Android scans for that saved member's exact setup
SSID, connects to `192.168.4.1:8090`, verifies the returned device ID and setup
SSID, and continues to customer Wi-Fi selection.

The app does not contact the old home address to trigger setup, and it does not
offer QR-based maintenance or physical factory reset. Removing a camera from
the app changes Android membership only and never modifies the Pi.

## Bounded physical AP test

To test AP visibility while preserving saved NetworkManager profiles:

```bash
sudo systemctl stop golfcam-provision.service
sudo sh -c 'set -a; . /etc/golfcam/provision.env; exec /usr/bin/python3 /opt/golfcam/provision.py --force-setup --setup-duration-seconds 60'
sudo systemctl start golfcam-provision.service
```

The first command prevents two provisioning parents from competing. During the
bounded run the current connection drops, the identity-specific setup SSID and
port-8090 API become available, and after 60 seconds cleanup restores
NetworkManager and verifies saved-network reconnection. Startup or hand-back
failure exits non-zero. Saved profiles and autoconnect settings are untouched.

## Physical redeployment

Deploy one camera first and retain physical access:

1. Back up `/var/lib/golfcam/device.json`, `/etc/golfcam/provision.env`, and
   `/etc/NetworkManager/system-connections/`.
2. Verify the saved ID is `GC-A001` (or `GC-A002`) and do not reinitialize it.
3. Stop `golfcam-provision.service`.
4. Install the updated Python files, service unit, and protected environment
   file. Disable and remove any installed `golfcam-provision.path`; remove
   obsolete pairing/action environment keys. Existing `pairing.json` is no
   longer read and can be archived after confirming the rollback.
5. Run `systemctl daemon-reload`, then enable/start only
   `golfcam-provision.service`.
6. Reboot with normal Wi-Fi available and verify the service remains dormant.
7. Run the bounded AP test; verify the correct setup SSID, DHCP, port 8090, and
   subsequent normal-Wi-Fi recovery.
8. Install the matching Android build and exercise Camera 1, Camera 2, role
   assignment, Change Wi-Fi, and post-202 rediscovery.
9. Repeat independently on the second Pi only after the first passes.

Do not copy `device.json` or NetworkManager profiles between cameras.
