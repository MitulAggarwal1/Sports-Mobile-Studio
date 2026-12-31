# Run from the reviewed Windows checkout. Never load a command from the upload.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('face', 'dtl')][string]$Role,
    [Parameter(Mandatory)][ValidateSet('install', 'rollback')][string]$Action,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9][A-Za-z0-9.-]{0,252}$')][string]$CameraHost,
    [string]$Archive = '.\GolfCam-Pi-Build-10.tar.gz'
)
$ErrorActionPreference = 'Stop'
$expected = '7231c78b86756845f7076081cee06e50789b7a5d96e2fb235a9d6ce7de49bb53'
$target = "golf@$CameraHost"
$Action = $Action.ToLowerInvariant()
$Role = $Role.ToLowerInvariant()

# Sent directly over SSH. The remote login shell opens the untrusted upload
# before sudo runs. Only root can write the copy that is checked and unpacked.
$stage = @'
set -o pipefail
umask 077
cd /root
if [[ $1 == install ]]; then
    mkdir -m 0700 golfcam-build10-preview
fi
cd -P golfcam-build10-preview
[[ $PWD == /root/golfcam-build10-preview && $(stat -c %u:%g:%a .) == 0:0:700 ]] || exit 1
if [[ $1 == install ]]; then
    head -c 1048576 > candidate.tar.gz
fi
[[ -f candidate.tar.gz && ! -L candidate.tar.gz && $(stat -c %u:%g:%a candidate.tar.gz) == 0:0:600 ]] || exit 1
echo $3 \*candidate.tar.gz | sha256sum --strict --check -
payload=$(mktemp -d payload.XXXXXXXXXX)
tar --no-same-owner --no-same-permissions -xzf candidate.tar.gz -C $payload
cd $payload
sha256sum --strict --check SHA256SUMS
exec /bin/bash ./preview-transition.sh $1 $2
'@
$stage = $stage.Replace("`r", '')
$command = "sudo /usr/bin/env -i HOME=/root PATH=/usr/sbin:/usr/bin:/sbin:/bin /bin/bash -ceu '$stage' golfcam $Action $Role $expected"
$upload = $null
try {
    if ($Action -eq 'install') {
        $bundle = (Resolve-Path -LiteralPath $Archive).Path
        if ((Get-FileHash -LiteralPath $bundle -Algorithm SHA256).Hash -ne $expected) {
            throw 'Archive SHA-256 mismatch. No transfer attempted.'
        }
        $path = ssh -o StrictHostKeyChecking=yes $target 'mktemp /tmp/golfcam-build10.XXXXXXXXXX'
        if ($LASTEXITCODE -ne 0 -or $path -isnot [string] -or $path -cnotmatch '\A/tmp/golfcam-build10\.[A-Za-z0-9]{10}\z') {
            throw 'Unexpected upload path. Stop and inspect the camera.'
        }
        $upload = $path
        scp -o StrictHostKeyChecking=yes $bundle "${target}:$upload"
        if ($LASTEXITCODE -ne 0) { throw 'Archive transfer failed.' }
        $command += " < $upload"
    }
    ssh -t -o StrictHostKeyChecking=yes $target $command
    if ($LASTEXITCODE -ne 0) { throw "$Role $Action failed. Inspect staging and backup before retrying." }
} finally {
    if ($upload) {
        ssh -o StrictHostKeyChecking=yes $target "unlink -- $upload"
        if ($LASTEXITCODE -ne 0) { Write-Warning "Temporary upload remains at $upload on $target." }
    }
}
