# GolfCam Wi-Fi provisioning

Provisioning is a separate process from `src/app.py`. It does not change the
recording API, H264/PTS/mkvmerge/ffmpeg pipeline, or MediaMTX.

## Why setup mode uses hostapd

Physical testing on a Raspberry Pi Zero W running Debian trixie and
NetworkManager 1.52.1 showed that both a custom NetworkManager AP profile and
`nmcli device wifi hotspot` failed after about 25 seconds with
`supplicant-timeout` / “Hotspot network creation took too long”. The radio
advertised AP support, country `CH` was configured, and explicitly selecting
2.4 GHz channel 6 did not help.

NetworkManager is therefore used only for normal/customer client Wi-Fi.
Temporary setup mode is owned explicitly by `hostapd` and a dedicated
`dnsmasq` process.

## Packages and installed files

Install dependencies during image provisioning; the running service never
installs packages:

```bash
sudo apt update
sudo apt install --yes network-manager hostapd dnsmasq python3-flask
# On the dedicated GolfCam image, after confirming no other configuration uses
# these distribution-wide units:
sudo systemctl disable --now hostapd.service dnsmasq.service
```

GolfCam starts the binaries directly with private configuration; it does not
start, stop, or modify unrelated system-wide dnsmasq configuration. Do not run
the disable command on a non-dedicated host without first auditing its services.

Install these repository files:

```text
camera/src/provision.py                 -> /opt/golfcam/provision.py
camera/src/device_identity.py           -> /opt/golfcam/device_identity.py
camera/systemd/golfcam-provision.service -> /etc/systemd/system/golfcam-provision.service
camera/config/provision.env.example     -> /etc/golfcam/provision.env (edited, mode 0600)
/var/lib/golfcam/device.json            -> generated once during installation
```

Runtime-only files are created mode 0600 below `/run/golfcam-provision/` and
removed when setup mode stops:

```text
hostapd.conf
dnsmasq.conf
hostapd.pid
dnsmasq.pid
hostapd-control/
```

## Device identity

Initialize identity once; startup refuses to generate or replace it silently:

```bash
sudo install -d -m 0700 /var/lib/golfcam
sudo python3 /opt/golfcam/provision.py --init-device-id GC-A7F2
sudo chown golf:golf /var/lib/golfcam /var/lib/golfcam/device.json
sudo chmod 0700 /var/lib/golfcam
sudo chmod 0600 /var/lib/golfcam/device.json
# Omitting GC-A7F2 generates one once and prints it for factory records.
```

`/var/lib/golfcam/device.json` contains `deviceId`, `hardwareRevision`, nullable
`role`, and `setupSsid`. Identity is never based on an IP address.
The `golf` service account owns the directory and file so the normal port-8080
service can atomically persist role assignment. The root provisioning service
retains access without changing ownership.

## wlan0 ownership state machine

```text
boot
  -> wait for NetworkManager
  -> normal Wi-Fi grace period
     | associated as client -> dormant; hostapd/dnsmasq/API are absent
     ` not associated
        -> wait until recording is idle
        -> best-effort customer scan while NetworkManager owns wlan0
        -> nmcli device disconnect wlan0
        -> nmcli device set wlan0 managed no
        -> ip link set wlan0 up
        -> ip address replace 192.168.4.1/24 dev wlan0
        -> start/check dedicated dnsmasq
        -> start/check dedicated hostapd
        -> expose provisioning API on 192.168.4.1:8090

credentials accepted (HTTP 202 returned before transition)
  -> wait until recording is idle
  -> stop hostapd
  -> stop dedicated dnsmasq
  -> remove 192.168.4.1/24
  -> flush stale wlan0 addresses and IPv4/IPv6 routes
  -> cycle wlan0 down/up
  -> nmcli device set wlan0 managed yes
  -> reload NetworkManager connection files
  -> poll until wlan0 is managed/client-ready
  -> create/update only the GolfCam-managed customer profile
  -> activate it with bounded timeout
     | success -> connected
     ` failure -> pre-AP scan -> managed no -> restore dnsmasq/hostapd/AP
```

The handoff prevents NetworkManager and hostapd from owning `wlan0`
simultaneously. Controlled SIGTERM/SIGINT shutdown also stops both child
processes, removes the address, and returns `wlan0` to NetworkManager. systemd's
control-group process handling cleans child processes if the parent fails;
`/run` is cleared at reboot. Setup start/stop operations are idempotent and
partial startup failures are cleaned before systemd retries.

Entering setup never deletes or modifies unrelated NetworkManager profiles.
GolfCam customer profiles are deterministically named
`golfcam-wifi-<first 12 hex characters of SHA-256(SSID)>`, use DHCP,
autoconnect, and priority 100.

## hostapd configuration

The generated private configuration uses:

```text
interface=wlan0
driver=nl80211
country_code=CH                 # configurable
ssid=GolfCam-Setup-<suffix>     # from persistent identity
hw_mode=g                       # 2.4 GHz
channel=6                       # configurable prototype default
ignore_broadcast_ssid=0
wpa=2
wpa_key_mgmt=WPA-PSK
rsn_pairwise=CCMP
```

The WPA2 passphrase comes only from protected `GOLFCAM_SETUP_PASSWORD` service
environment. No production secret is committed. `hostapd` runs in the
foreground as a child of the provisioning unit; the system-wide hostapd service
is not used.

## dnsmasq configuration

The generated dedicated configuration binds dynamically to `wlan0`, provides
DHCP `192.168.4.10`–`192.168.4.50`, advertises `192.168.4.1` as router and DNS,
and resolves all DNS names locally to `192.168.4.1`. It does not configure NAT
or internet forwarding. `dnsmasq` runs in the foreground with its own config
and PID file and does not edit `/etc/dnsmasq.conf`.

## Wi-Fi scanning limitation

The Pi Zero W has one Wi-Fi radio. Active scanning through nl80211 while that
same interface is serving a hostapd AP can disrupt clients or require channel
changes, and has not been demonstrated safe on this hardware. The service does
not live-scan during setup mode.

Instead, it makes a best-effort NetworkManager scan immediately before handing
the interface to hostapd and returns that cached, deduplicated list from
`GET /provision/networks` with:

```json
{"scanMode":"pre_ap_cache","manualSsidSupported":true,"networks":[]}
```

The cache may be stale or empty. Android labels this limitation and always
offers manual SSID entry, including secured and open networks. Reliability of
the setup AP takes precedence over a live list.

## API and recovery

- `GET /provision/status` returns identity, setup state, scan mode, target SSID,
  and the last connection error.
- `GET /provision/networks` returns the pre-AP cache.
- `POST /provision/wifi` accepts `{"ssid":"…","password":"…"}`.

The HTTP server is created only after the setup IP, dnsmasq, and hostapd have
all started successfully. Passwords are never logged or returned. NetworkManager
stores the customer credential because it must reconnect after reboot. A failed
customer association restores the setup network and error state so Android can
reconnect and retry without SSH or SD-card access.

If that recovery AP cannot start, the worker marks a fatal recovery state,
shuts down the API server loop, and exits the unit as failed so systemd performs
a clean retry instead of leaving an unreachable process alive.

“Started successfully” includes a bounded `hostapd_cli ping` readiness check
against the private control socket; a merely running process is not sufficient.
dnsmasq and hostapd early exits or readiness timeouts abort API startup, clean
the setup address/processes, return the interface to NetworkManager, and leave
diagnostics in the service journal.

### Hardened-service runtime files

The dedicated dnsmasq configuration explicitly sets:

```text
dhcp-leasefile=/run/golfcam-provision/dnsmasq.leases
```

It never uses the distribution default `/var/lib/misc/dnsmasq.leases` and does
not use `/etc/dnsmasq.conf`. systemd creates `/run/golfcam-provision` through
`RuntimeDirectory=golfcam-provision` with mode 0700. The private hostapd/dnsmasq
configuration, PID files, hostapd control socket, and DHCP lease file all live
there and are removed after their child processes stop. `ProtectSystem=strict`
remains enabled; `/var/lib/misc` is not writable or allow-listed.

The remaining persistent writes are `/var/lib/golfcam` for identity, pairing,
and durable action state, and `/etc/NetworkManager/system-connections` through
NetworkManager for GolfCam-owned Wi-Fi profiles. Both are already present in the
unit's `ReadWritePaths`. Interface addresses/routes and NetworkManager control
operations do not require another provisioning-owned filesystem path.

For a durable authenticated action, setup AP startup failure restores normal
Wi-Fi and retains the action marker, but exits the systemd invocation
successfully after logging the cause. Consequently `Restart=on-failure` does not
repeatedly disconnect wlan0 for the same deterministic local error. An explicit
`systemctl restart golfcam-provision.service` or the next boot retries the
retained action. Manual `--force-setup` and non-action automatic fallback still
return non-zero on startup failure, preserving their existing diagnostics and
retry behavior.

## Configuration

Copy `config/provision.env.example` to `/etc/golfcam/provision.env`, replace the
placeholder credential, and set mode 0600. Important settings include:

```text
GOLFCAM_SETUP_PASSWORD=<development/per-device value>
GOLFCAM_WIFI_COUNTRY=CH
GOLFCAM_SETUP_CHANNEL=6
GOLFCAM_WIFI_GRACE_SECONDS=45
GOLFCAM_CONNECT_TIMEOUT_SECONDS=35
GOLFCAM_NM_REACQUIRE_TIMEOUT_SECONDS=15
GOLFCAM_NM_RECONNECT_TIMEOUT_SECONDS=15
GOLFCAM_NM_RECOVERY_ATTEMPTS=2
GOLFCAM_NM_MAX_RECOVERY_PROFILES=5
```

For Android development, put the same temporary setup credential in the user's
uncommitted `~/.gradle/gradle.properties`, or enter it in memory in onboarding.
Production still requires per-device credential injection, QR/authenticated
pairing, secret rotation, and a defined factory-reset identity policy.

## Development-only forced setup test

`--force-setup` bypasses only the connected-Wi-Fi dormant decision. It still
waits for NetworkManager readiness, waits while the camera is recording or
processing, and uses the normal identity, protected setup password, ownership
handoff, hostapd/dnsmasq configuration, and port-8090 API. It does not delete a
profile or change any profile's autoconnect setting.

For a bounded AP visibility test, stop the installed provisioning unit first so
two provisioning processes cannot compete, then load its protected environment
and run the deployed script directly:

```bash
sudo systemctl stop golfcam-provision.service
sudo sh -c 'set -a; . /etc/golfcam/provision.env; exec /usr/bin/python3 /opt/golfcam/provision.py --force-setup --setup-duration-seconds 60'
sudo systemctl start golfcam-provision.service
```

Expect the SSH connection to drop. `GolfCam-Setup-<suffix>`, DHCP, DNS, and the
API should remain available for 60 seconds if no credentials are submitted.
When the timer expires, the process stops hostapd and dnsmasq, removes
`192.168.4.1/24`, returns `wlan0` to NetworkManager, and asks NetworkManager to
connect using its existing saved profiles. The timeout does not interrupt a
credential submission that has already started.

If AP startup fails at any point, partial child processes and addressing are
cleaned, NetworkManager management is restored, saved-network connection is
requested, and the command exits non-zero. The same recovery runs on Ctrl+C or
SIGTERM. `--setup-duration-seconds` is rejected unless `--force-setup` is also
present and its value is positive.

### Physical hand-back result and revised recovery

Physical testing confirmed that hostapd/dnsmasq setup mode works on the Pi Zero
W: the forced setup SSID was visible and Android associated successfully. The
original 60-second teardown stopped the AP but did not reconnect FibreBox or a
saved iPhone hotspot until a power cycle. Both profiles still had
`autoconnect=yes`, proving the failure was runtime interface hand-back rather
than saved-profile damage.

The old hand-back only set `managed yes` and immediately issued one generic
device-connect request. It did not clear hostapd's external network state, wait
for NetworkManager/wpa_supplicant to recreate a usable client device, explicitly
activate saved profiles, or verify association.

Timed shutdown, signal cleanup, and AP-start failure recovery now perform this
bounded sequence:

1. Stop hostapd, then the dedicated dnsmasq process.
2. Delete the setup address, then flush remaining wlan0 addresses and IPv4/IPv6
   routes.
3. Cycle wlan0 down/up and return it to NetworkManager management.
4. Reload connection files without modifying them.
5. Poll NetworkManager device state through unmanaged/unavailable/configuring
   states until it is disconnected/client-ready or actually connected.
6. If autoconnect has not already restored state 100, enumerate existing Wi-Fi
   profiles with `autoconnect=yes`, sort by autoconnect priority, and explicitly
   activate them by UUID (up to the configured bounded maximum).
7. Verify state 100 and log the active profile. If still disconnected, repeat
   the complete interface-level recovery once.
8. If both attempts fail, raise an error so the bounded command exits non-zero.

The second attempt temporarily returns the interface to `managed no` before
repeating cleanup and reacquisition. Neither attempt changes autoconnect,
priority, credentials, or any other saved-profile property.

## Physical deployment and test procedure

Do this first on one spare Pi, not both production cameras:

1. Back up `/etc/NetworkManager/system-connections/` and the current service files.
2. Install `hostapd`, `dnsmasq`, and `python3-flask`; verify `hostapd -v`,
   `dnsmasq --version`, `nmcli --version`, and `iw list` AP support.
3. Confirm regulatory country and channel 6 legality with `iw reg get`.
4. Confirm no unrelated always-on hostapd/dnsmasq instance owns `wlan0`, UDP 67,
   or port 53 on the setup address.
5. Install the files listed above, initialize identity once, protect the
   environment file, then run `systemctl daemon-reload` and enable/start only
   `golfcam-provision.service`.
6. With normal Wi-Fi saved, reboot and verify the service remains dormant and
   neither hostapd nor the dedicated dnsmasq child remains active.
7. Make saved networks unavailable, reboot, and verify SSID broadcast, WPA2
   association, a lease in `192.168.4.10`–`.50`, Pi address `192.168.4.1`, and
   all three port-8090 endpoints.
8. Provision a valid 2.4 GHz network; verify HTTP 202 precedes AP loss,
   NetworkManager regains ownership, and Android rediscovers port 8080.
9. Repeat with a wrong password; wait for the setup AP to return, reconnect, and
   verify `/provision/status` exposes the failure without exposing credentials.
10. Test an SSID absent from the cached list through manual Android entry.
11. Start a real recording and confirm setup/client transitions wait through
    recording and processing.
12. Test service restart and Pi power loss during setup and during customer
    activation; verify no stale child process or permanently unmanaged wlan0.

## Production per-device pairing

Production setup uses a separate `/var/lib/golfcam/pairing.json` file:

```json
{
  "version": 1,
  "pairingSecret": "32-url-safe-random-characters"
}
```

The secret is generated from 24 bytes (192 bits) of `secrets` entropy. The file
is mode 0600 and owned by the `golf` service account so the port-8080 process can
verify pairing proofs while root-run provisioning can configure hostapd. It is
never included in `/device`, `/health`, `/status`, provisioning status, normal
logs, role state, or Android DataStore. Role changes and customer factory reset
do not touch this file.

The stored/QR value is a master secret, not a protocol key. Pi and mobile clients
derive independent keys using HMAC-SHA256 over these exact UTF-8 labels:

```text
wifiKey        = HMAC-SHA256(masterSecret, "golfcam:v1:key:setup-wifi")
maintenanceKey = HMAC-SHA256(masterSecret, "golfcam:v1:key:maintenance")
setupPassword  = unpadded Base64URL(wifiKey)
```

`setupPassword` is 43 characters using only `A-Z`, `a-z`, `0-9`, `_`, and `-`,
so it is a valid hostapd/WPA2 passphrase. It is derived in memory and is not
stored in another file. hostapd and Android's `WifiNetworkSpecifier` receive only
this derived setup password. Maintenance proof HMAC receives only the 32-byte
derived maintenance key. Neither derived key crosses HTTP or enters UI, logs, or
DataStore. The development-only password fallback remains a direct manually
configured WPA2 password and does not participate in production pairing.

The versioned, platform-neutral QR payload is a URI:

```text
golfcam://pair?v=1&product=GolfCam&id=GC-A001&ssid=GolfCam-Setup-A001&secret=<secret>
```

Android and future iOS clients must validate the scheme, host, version,
product, device ID, setup SSID, and secret encoding. Android additionally
requires both the setup API's `deviceId` and `setupSsid` to match the scan. The
secret is held only in a redacting in-memory credential wrapper until
`WifiNetworkSpecifier` accepts the setup-network request. Process death requires
a new scan; no transient secret persistence is used.

Android scanning uses Google Code Scanner 16.1.0, restricted to QR format with
auto-zoom. Google Play services owns the camera UI, performs recognition on the
device, and does not require GolfCam to request Android camera permission. A
cancelled or failed scan can be retried. Debug builds may expose the explicitly
configured development-camera path; release builds contain no universal setup
credential and require a per-device scan.

### Manufacturing initialization

Identity and pairing are separate, one-time operations. For a new unit, identity
can be initialized together with pairing:

```bash
sudo install -d -o golf -g golf -m 0700 /var/lib/golfcam
sudo python3 /opt/golfcam/provision.py \
  --init-device-id GC-A001 --init-pairing \
  --identity-path /var/lib/golfcam/device.json \
  --pairing-path /var/lib/golfcam/pairing.json \
  > /root/GC-A001-pairing-uri.txt
```

For the already-manufactured prototypes, preserve their existing identities and
initialize only the missing pairing credential:

```bash
# Run on GC-A001 after verifying device.json says GC-A001.
sudo python3 /opt/golfcam/provision.py --init-pairing \
  --identity-path /var/lib/golfcam/device.json \
  --pairing-path /var/lib/golfcam/pairing.json \
  > /root/GC-A001-pairing-uri.txt

# Run independently on GC-A002 after verifying device.json says GC-A002.
sudo python3 /opt/golfcam/provision.py --init-pairing \
  --identity-path /var/lib/golfcam/device.json \
  --pairing-path /var/lib/golfcam/pairing.json \
  > /root/GC-A002-pairing-uri.txt
```

`--init-pairing` refuses to overwrite an existing credential. Only a controlled
service/manufacturing operation may use `--rotate-pairing`; rotation invalidates
the printed label and therefore must produce and apply a replacement label.
Customer factory reset never uses rotation.

Generate each QR on an offline manufacturing workstation, for example:

```bash
umask 077
qrencode -l M -o GC-A001-pairing.png < GC-A001-pairing-uri.txt
qrencode -l M -o GC-A002-pairing.png < GC-A002-pairing-uri.txt
```

Do not combine the files, email them, upload them, place them in source control,
or include customer Wi-Fi details. Verify each printed code against the intended
device ID/SSID, apply it only to that physical enclosure, restrict access to the
temporary text/PNG files, and securely erase the manufacturing copies according
to the station's storage policy after label verification.

### Authenticated setup entry and threat model

A reachable camera exposes a public, 60-second pairing challenge containing a
random nonce, device ID, purpose, and expiry. The app sends
`HMAC-SHA256(maintenanceKey, "golfcam:v1:<purpose>:<deviceId>:<nonce>")` in a JSON
POST body. The raw or derived keys are never sent in a URL or request. Nonces are
single-use (including after an incorrect proof), expired entries are pruned, and
the in-memory challenge set is bounded. Knowledge of the QR secret authorizes
local `enter-setup` and `factory-reset`; ordinary LAN users can obtain a
challenge but cannot produce the proof. TLS is not assumed on the local MVP LAN,
so physical QR confidentiality and 192-bit secret entropy are the security root.

After authentication and the normal recording/processing busy check, port 8080
atomically writes a non-secret pending-action marker. The systemd path unit starts
the root provisioning service. The marker survives a service restart and is
removed only after the setup AP starts, making the action idempotent across power
loss. Install and enable both units:

```bash
sudo install -m 0644 /opt/golfcam/systemd/golfcam-provision.path /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now golfcam-provision.service golfcam-provision.path
```

### Change Wi-Fi, factory reset, and lost-network recovery

Change Wi-Fi requires selecting the assigned camera and scanning its physical QR
again. The app authenticates `enter-setup`, joins that exact AP, provisions as
before, rediscovers the same device ID, refreshes its address, and preserves the
Face-On/DTL role and pairing credential.

Customer factory reset also requires QR proof and confirmation. It preserves
`deviceId`, `hardwareRevision`, and `pairing.json`; clears the role; deletes only
NetworkManager Wi-Fi profiles whose name starts `golfcam-wifi-` and whose type is
Wi-Fi; then enters setup mode. Unrelated NetworkManager profiles are never
deleted. The app removes that camera from saved system membership only after the
Pi returns HTTP 202. Busy cameras return HTTP 409.

If a router disappears before Change Wi-Fi, normal boot fallback still exposes
the per-device `GolfCam-Setup-XXXX` AP after the existing grace period. Scanning
the label supplies the exact SSID and credential, so recovery needs neither SSH
nor an SD card. A future physical reset button or boot gesture is still required
for failures where the camera cannot boot far enough to run provisioning or the
printed label has been lost; a LAN-only software API cannot safely solve that
case.

### Physical deployment to GC-A001 and GC-A002

No deployment is performed by this repository change. For each Pi independently:

1. Back up `/var/lib/golfcam/device.json`, verify its existing device ID, and do
   not run `--init-device-id`.
2. Install the updated Python modules, systemd service/path files, and environment
   examples using the established deployment ownership.
3. Create `/var/lib/golfcam` as `golf:golf` mode 0700 if needed, then run the
   matching prototype `--init-pairing` command above once.
4. Verify `pairing.json` is owned by `golf:golf`, mode 0600, and is absent from
   `/device`, `/health`, and `/status` responses.
5. Set `GOLFCAM_ALLOW_DEVELOPMENT_SETUP_PASSWORD=false`, remove the universal
   `GOLFCAM_SETUP_PASSWORD`, install/enable `golfcam-provision.path`, and reload
   systemd. Do one camera first and retain physical access.
6. Print and apply that camera's QR securely, scan it with the debug Android build,
   and validate normal provisioning, Change Wi-Fi, busy rejection, factory reset,
   automatic fallback, role preservation, and rediscovery.
7. Repeat independently for the second camera. Never copy `pairing.json` or a QR
   payload between GC-A001 and GC-A002.
