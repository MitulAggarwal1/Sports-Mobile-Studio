# GolfCam Android MVP

Landscape-first native Android controller and dual-video review app for the
GolfCam Raspberry Pi prototype.

## Architecture

`Compose UI → MainViewModel → CameraRepository → DemoCameraRepository | SshCameraRepository`

The UI has no SSH dependency. The temporary SSH repository can later be replaced
by a REST repository without changing capture or review screens.

The SSH implementation uses SSHJ 0.40.0, the current stable Maven Central release
when this prototype was implemented. It supports command execution, OpenSSH
Ed25519 keys, SFTP, timeouts, and pinned host-key verification.

## Prototype warning

SSH is for private hardware testing only. It is not the intended production
camera protocol. No passwords or private keys are included in the source or APK.

## Android Studio

1. Open this directory in Android Studio.
2. Allow Gradle sync to finish.
3. Run on an emulator for Demo mode or a physical Android phone for real cameras.

Demo mode remains the default and uses public sample videos. Real SSH mode never
uses sample videos.

## Real-camera setup

1. Connect the Android phone and both Pi Zeros to the same Wi-Fi network or
   iPhone hotspot.
2. Open **Settings** in GolfCam.
3. Select **Real cameras over SSH**.
4. Select **Import private key** and choose the private `id_ed25519` file, not
   `id_ed25519.pub`. Its public key must already be in
   `/home/golf/.ssh/authorized_keys` on both Pis. Password-protected keys are not
   supported by this prototype.
5. Test both cameras. GolfCam detects the active IPv4 subnet, scans SSH port 22,
   authenticates responsive devices, and identifies `golfcam1` and `golfcam2`
   by running `hostname`. On first contact, compare and approve the displayed
   SHA-256 fingerprint. You can obtain the Pi fingerprint with:

   `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`

6. Save settings. Recording is enabled only after both cameras pass SSH,
   Camera Module 3, executable, and directory checks.

Discovery uses the prefix reported by Android `LinkProperties`, probes TCP port
22 with sockets bound to the active Wi-Fi `Network`, and identifies responsive
devices with the SSH `hostname` command. Saved addresses are tested first and a
subnet scan starts automatically if either saved camera fails. Settings retains
an optional manual IP override for diagnosis.

The temporary developer diagnostics card reports the phone IPv4 address, prefix,
subnet, candidate and scanned counts, port 22 matches, SSH authentication
failures, and all hostnames returned during the scan.

### Manual IP diagnosis

Entering a **Manual IP override** disables automatic discovery for that camera
setup. The Test connection action connects only to the entered address,
authenticates with the imported key, and executes only `hostname`. The card
shows SSH connection state, authentication state, exit code, stdout, and stderr.
Clear both manual overrides to re-enable cached-address checks and automatic
subnet discovery.

### Android SSH cryptography

SSHJ 0.40.0 is aligned to Bouncy Castle 1.80.2. Android's older built-in
provider also uses the name `BC`, so the app replaces that conflicting
registration with the packaged 1.80.2 provider before creating an SSH
connection. It self-tests X25519; if unavailable, X25519/Curve25519 hybrid KEX
factories are removed and SSHJ negotiates a supported ECDH/Diffie-Hellman
alternative with OpenSSH. Manual SSH diagnostics show the Android API, selected
provider, preferred KEX, and negotiated KEX.

The imported private key is AES-GCM encrypted using an Android Keystore key and
stored in app-private internal storage. Removing the key deletes both the
encrypted file and its Keystore key.

## Capture workflow

The app opens both SSH connections, checks both cameras, removes stale files,
launches both `rpicam-vid` commands concurrently, converts on each Pi, validates
both MP4 sizes, and downloads both files concurrently through SFTP. Downloads use
`.part` files and are promoted only after validation.

Captures are private to the app under:

`files/captures/<capture-id>/face.mp4`

`files/captures/<capture-id>/dtl.mp4`

## Troubleshooting

- **Cameras are not discovered:** confirm all three devices use the same Wi-Fi
  subnet, SSH is running on port 22, and the imported key authenticates both Pis.
- **Connection timeout:** verify the Pi is powered, SSH is running, and hotspot
  client isolation is not blocking peer traffic.
- **Authentication failed:** import the matching private key and confirm its
  public key is authorized on both Pis.
- **Host key changed:** do not reset the fingerprint until you have verified why
  the Pi identity changed.
- **Camera unavailable:** run `rpicam-vid --list-cameras` and confirm it reports
  `imx708`.
- **Recording missing/too small:** confirm `rpicam-vid`, `ffmpeg`, free space,
  and write access under `/home/golf`.
- **SFTP failed:** keep the app open, check Wi-Fi signal, and retry. Partial files
  are deleted automatically.

An emulator may not be bridged onto the camera subnet. Use a physical Android
phone on the same network for hardware validation.

## Verification

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:lintDebug
```

Unit tests use a fake SSH transport and do not require real cameras.
