#!/bin/bash
# Run on one approved, idle GolfCam at a time. See preview-transition.md.
set -Eeuo pipefail
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
cd -P -- "$(dirname -- "$0")"
app=/opt/golfcam/app.py
rule=/etc/polkit-1/rules.d/49-golfcam-preview.rules
dropin=/etc/systemd/system/golfcam.service.d/preview.conf
backup=/var/backups/golfcam-before-build10-preview
original=96610159d8029d665390ad0d1e93ac99abd44f053e9a2562ff30c295e5f61782
die() { echo "$*" >&2; exit 1; }
[[ $EUID == 0 ]] || die "Administrator access needed for installation or rollback."
[[ $# == 2 && ( $2 == face || $2 == dtl ) ]] || die "Usage: $0 install|rollback face|dtl"
# The trusted launcher checks the outer archive before extraction. Refuse
# loose files, writable staging directories and re-used user-owned payloads.
stage=/root/golfcam-build10-preview
[[ $PWD == "$stage"/payload.* && ${PWD%/*} == "$stage" ]] || die "Run from a verified staging directory."
for dir in "$stage" "$PWD"; do
    [[ ! -L $dir && $(stat -c %u:%g:%a -- "$dir") == 0:0:700 ]] || die "Unsafe staging directory: $dir"
done
for file in SHA256SUMS preview-transition.sh app.py 49-golfcam-preview.rules preview.conf; do
    [[ -f $file && ! -L $file && $(stat -c %u:%g:%a -- "$file") == 0:0:600 ]] || die "Unsafe staged file: $file"
done
sha256sum --strict --check SHA256SUMS
role=$2
status() { curl -fsS --max-time 3 http://127.0.0.1:8080/status; }
check_idle() {
    status | python3 -c '
import json,sys
s=json.load(sys.stdin)
if s.get("role") != sys.argv[1] or s.get("busy") is not False:
    sys.exit("Wrong role or camera busy. Stop here.")
print("Checked idle camera", s.get("deviceId"), s["role"])
' "$role"
}
verify_api() {
    for attempt in {1..15}; do
        if curl -fsS --max-time 1 http://127.0.0.1:8080/health >/dev/null 2>&1; then
            check_idle
            return
        fi
        sleep 1
    done
    echo "REST health check failed. Inspect journalctl -u golfcam.service." >&2
    return 1
}
verify_preview() {
    systemctl is-active --quiet mediamtx.service
    python3 - <<'PY'
import socket, time
for attempt in range(20):
    try:
        with socket.create_connection(("127.0.0.1",8554),timeout=1) as s:
            s.sendall(b"OPTIONS rtsp://127.0.0.1:8554/preview RTSP/1.0\r\nCSeq: 1\r\n\r\n")
            if s.makefile("rb").readline(256).startswith(b"RTSP/1.0 200 "):
                break
    except OSError:
        pass
    time.sleep(0.25)
else:
    raise SystemExit("MediaMTX did not answer RTSP OPTIONS")
PY
}
rollback() {
    [[ -f $backup/complete && $(cat "$backup/role") == "$role" ]] || die "No matching backup."
    echo "$original  $backup/app.py" | sha256sum -c -
    if status >/dev/null 2>&1; then check_idle; fi
    for file in "$app" "$rule" "$dropin"; do
        if [[ -e $file ]]; then
            cmp -s "$file" "$backup/$(basename "$file").candidate" ||
                { [[ $file == "$app" ]] && cmp -s "$file" "$backup/app.py"; } ||
                die "File changed independently. Inspect $file and $backup before restoring."
        fi
    done
    systemctl stop golfcam.service
    cp -a -- "$backup/app.py" "$app"
    rm -f -- "$rule" "$dropin"
    if [[ -f $backup/created-directory ]]; then rmdir -- "$(dirname "$dropin")" || true; fi
    systemctl daemon-reload
    if [[ -f $backup/preview-active ]]; then
        systemctl start mediamtx.service
        verify_preview
    else
        systemctl stop mediamtx.service
    fi
    systemctl start golfcam.service
    verify_api
    echo "Restored the prior camera service. Backup retained in $backup."
}
case "$1" in
    rollback) rollback; exit 0 ;;
    install) ;;
    *) die "Expected install or rollback." ;;
esac
check_idle
[[ $(systemctl show golfcam.service -p User --value) == golf ]] || die "Unexpected Flask service user."
[[ $(systemctl show mediamtx.service -p KillMode --value) == control-group ]] || die "MediaMTX must stop its control group."
[[ -d /etc/polkit-1/rules.d && -x /usr/bin/systemctl ]] || die "Missing systemctl or polkit rules support."
systemctl is-active --quiet polkit.service || die "polkit.service must already be available."
[[ -f $app && ! -L $app ]] || die "Expected a regular $app"
echo "$original  $app" | sha256sum -c -
for file in "$rule" "$dropin" "$backup"; do
    [[ ! -e $file && ! -L $file ]] || die "Refusing to replace $file"
done
# A root-run preview service must have administrator-controlled inputs.
for file in /usr/local/bin/mediamtx /etc/mediamtx/mediamtx.yml "$(systemctl show mediamtx.service -p FragmentPath --value)"; do
    [[ -f $file ]] || die "Missing $file"
    if runuser -u golf -- test -w "$file" || runuser -u golf -- test -w "$(dirname "$file")"; then
        die "Unsafe MediaMTX permissions on $file or its parent"
    fi
done
python3 -c 'import ast,pathlib; ast.parse(pathlib.Path("app.py").read_text())'
install -d -m 0700 "$backup"
cp -a -- "$app" "$backup/app.py"
echo "$role" > "$backup/role"
if systemctl is-active --quiet mediamtx.service; then touch "$backup/preview-active"; fi
if [[ ! -d /etc/systemd/system/golfcam.service.d ]]; then touch "$backup/created-directory"; fi
for file in app.py 49-golfcam-preview.rules preview.conf; do
    install -o root -g root -m 0644 "$file" "$backup/$file.candidate"
done
touch "$backup/complete"
recover() {
    trap - ERR
    echo "Installation failed. Attempting rollback." >&2
    rollback
    exit 1
}
trap recover ERR
systemctl stop golfcam.service
install -m 0644 -o root -g root "$backup/49-golfcam-preview.rules.candidate" "$rule"
install -D -m 0644 -o root -g root "$backup/preview.conf.candidate" "$dropin"
systemctl daemon-reload
# Test exactly the unprivileged operations used by Flask, without prompting.
# Allow polkit to notice the new file before the first attempt.
sleep 1
runuser -u golf -- /usr/bin/systemctl --no-ask-password stop mediamtx.service
test "$(systemctl show mediamtx.service -p ActiveState --value)" = inactive
test "$(systemctl show mediamtx.service -p MainPID --value)" = 0
runuser -u golf -- /usr/bin/systemctl --no-ask-password start mediamtx.service
verify_preview
install -m 0644 -o root -g root "$backup/app.py.candidate" "$app"
systemctl start golfcam.service
verify_api
status | python3 -c 'import json,sys; s=json.load(sys.stdin); sys.exit(0 if all(k in s for k in ["recordingActive","firstFrameCapturedAt","previewError"]) else 1)'
trap - ERR
echo "Installed on $role. Check both real video and recording before accepting."
