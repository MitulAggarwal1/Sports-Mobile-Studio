# Build 10 camera handoff deployment and rollback

**Wait for deployment approval before running camera commands.** This procedure assumes two verified camera addresses, SSH account `golf` with administrator access for installation, Raspberry Pi OS with systemd and JavaScript polkit rules, and the existing service paths. Confirm the roles and SSH host keys first. Hotspot leases can change. Keep both apps idle and close all preview clients, including FFmpeg. Save any wanted videos before testing a new recording.

## Private deployment prerequisites

The examples below use documentation addresses. Substitute the current, verified addresses for both roles. Pass the same address through `-CameraHost` on install and rollback. This source repository excludes the original deployment archive. Its recorded checksum describes the original reviewed package. An altered service requires a separately reviewed package, new checksums and a matching launcher before any deployment. Never bypass the digest checks.

## Package and scope

For the original deployment procedure, use the regenerated `GolfCam-Pi-Build-10.tar.gz` and `GolfCam-Pi-Build-10.tar.gz.sha256` beside the combined patch. Use only this edition. The archive contains the candidate Python service, polkit rule, systemd drop-in, [transaction script](preview-transition.sh) and file checksums, with Linux line endings. The expected SHA-256 for this exact archive is `7231c78b86756845f7076081cee06e50789b7a5d96e2fb235a9d6ce7de49bb53`.

The original script checks the local role and idle state, requires the timestamp-updated `/opt/golfcam/app.py` with SHA-256 `96610159d8029d665390ad0d1e93ac99abd44f053e9a2562ff30c295e5f61782`, and refuses to replace existing policy, drop-in or backup paths. Stop on any mismatch. Compare the actual sources before proceeding. It requires `golfcam.service` to run as `golf`, MediaMTX to use control-group termination and administrator-controlled inputs, and polkit to be active.

The new rule grants the local `golf` account only the **start** and **stop** verbs for `mediamtx.service`. All processes running under that account share the grant. It adds no sudoers entry. Existing administrative privileges must be reviewed separately. The design uses the systemd [manage-units action and unit/verb details](https://www.freedesktop.org/software/systemd/man/latest/org.freedesktop.systemd1.html) and [polkit rules](https://polkit.pages.freedesktop.org/polkit/polkit.8.html). Read-only service state checks use `systemctl show`. A drop-in requests MediaMTX when Flask starts again after a crash. No change to MediaMTX, its configuration, camera calibration, identity or Wi-Fi settings is included.

## Install one camera at a time

Use the [PowerShell launcher](Invoke-GolfCamPreview.ps1) from the reviewed checkout. It pins the archive digest independently of the upload. Verify both host keys and roles first. The launcher requires matching entries in OpenSSH `known_hosts`, a local PowerShell session with a terminal for sudo, and the current addresses of both cameras. Do not continue on a changed host key, role, digest or failed check.

1. Windows verifies the archive before transfer. Only the compressed bytes are uploaded to a temporary file as `golf`. The launcher requests deletion of that file on exit.
2. The remote login shell opens the upload as `golf`. A fixed command sent by the reviewed launcher copies at most 1 MiB into a new root-owned directory at `/root/golfcam-build10-preview` (`0700`). An existing directory stops installation.
3. Root checks the SHA-256 of the private `candidate.tar.gz` (`0600`) against the pinned value **before extraction**. Each invocation extracts into a fresh private subdirectory. It verifies `SHA256SUMS` before executing any packaged script. The installer checks ownership, modes and file hashes again before service changes.
4. Rollback checks the same retained archive against the same pinned value and extracts it afresh. Keep the root staging directory and backup until validation is complete. Never run a script from the upload directory or replace the expected digest with one obtained from a camera.

Run the setup block in Windows PowerShell. Use the same setup before rollback in a new session. The separate checksum file is provided for comparison. The launcher uses its own pinned value.

```powershell
# Start at the repository root.
$launcher = (Resolve-Path -LiteralPath '.\camera\deploy\Invoke-GolfCamPreview.ps1').Path
$bundle = '.\GolfCam-Pi-Build-10.tar.gz'
```

### Face-On

```powershell
& $launcher -Action install -Role face -CameraHost 192.0.2.21 -Archive $bundle
ssh -o StrictHostKeyChecking=yes golf@192.0.2.21 'systemctl is-active golfcam.service && systemctl is-active mediamtx.service && curl -fsS http://127.0.0.1:8080/status'
if ($LASTEXITCODE) { throw 'FO service check failed' }
ffmpeg -nostdin -hide_banner -loglevel error -stats -rtsp_transport tcp -timeout 15000000 -i rtsp://192.0.2.21:8554/preview -map 0:v:0 -frames:v 60 -an -f null -
if ($LASTEXITCODE) { throw 'FO RTSP check failed' }
```

Confirm `face`, `ready`, a null `previewError` and **60 decoded frames** before proceeding. This RTSP check briefly starts the on-demand source. Let FFmpeg exit.

### Down-the-Line

```powershell
& $launcher -Action install -Role dtl -CameraHost 192.0.2.22 -Archive $bundle
ssh -o StrictHostKeyChecking=yes golf@192.0.2.22 'systemctl is-active golfcam.service && systemctl is-active mediamtx.service && curl -fsS http://127.0.0.1:8080/status'
if ($LASTEXITCODE) { throw 'DTL service check failed' }
ffmpeg -nostdin -hide_banner -loglevel error -stats -rtsp_transport tcp -timeout 15000000 -i rtsp://192.0.2.22:8554/preview -map 0:v:0 -frames:v 60 -an -f null -
if ($LASTEXITCODE) { throw 'DTL RTSP check failed' }
```

Confirm the same results for `dtl`. Then follow the [physical acceptance checklist](../../ios/Build-10-device-checklist.md). The installer exercises both exact noninteractive commands as `golf` and verifies the REST and RTSP listeners. Only a real capture checks camera acquisition.

## Rollback

Close previews and stop recording first. Pause the rollout after any failure. If staging fails before extraction, no service changes have started. Inspect any existing staging directory and backup with an administrator before retrying. A checksum failure must be investigated before continuing.

The installer attempts automatic rollback on command failures after backup. Power loss or an interrupted session may require manual rollback. Use the setup block above and run **only the matching line** for a camera with a completed backup. Rollback uses the protected copy on that camera and requires no upload.

```powershell
& $launcher -Action rollback -Role face -CameraHost 192.0.2.21
& $launcher -Action rollback -Role dtl -CameraHost 192.0.2.22
```

Rollback restores the prior timestamp-capable script and its permissions from `/var/backups/golfcam-before-build10-preview`, removes only the new policy and drop-in, reloads systemd, restores the prior preview active/inactive state and restarts the previously running Flask service. It refuses unrelated edits. It retains the backup and staging directory for review. The prior service still has the original ownership limitation.

Verify each restored script against the original hash above. Check the logs if any command failed.

```powershell
ssh -t -o StrictHostKeyChecking=yes golf@192.0.2.21 'sudo sha256sum /opt/golfcam/app.py && sudo journalctl -u golfcam.service -u mediamtx.service -n 60 --no-pager'
ssh -t -o StrictHostKeyChecking=yes golf@192.0.2.22 'sudo sha256sum /opt/golfcam/app.py && sudo journalctl -u golfcam.service -u mediamtx.service -n 60 --no-pager'
```
