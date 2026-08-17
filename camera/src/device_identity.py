"""Canonical, non-secret GolfCam device identity persistence."""

from __future__ import annotations

import json
import os
import re
import secrets
from dataclasses import asdict, dataclass, replace
from pathlib import Path
from typing import Any


DEFAULT_IDENTITY_PATH = Path("/var/lib/golfcam/device.json")
DEVICE_ID_PATTERN = re.compile(r"^GC-[A-Z0-9]{4,32}$")
ALLOWED_ROLES = {"face", "dtl", None}


class ProvisioningError(RuntimeError):
    pass


@dataclass(frozen=True)
class DeviceIdentity:
    deviceId: str
    hardwareRevision: str
    role: str | None
    setupSsid: str

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


def create_identity(
    device_id: str | None = None,
    hardware_revision: str = "prototype-pizero-w",
) -> DeviceIdentity:
    value = (device_id or f"GC-{secrets.token_hex(2).upper()}").strip().upper()
    if not DEVICE_ID_PATTERN.fullmatch(value):
        raise ProvisioningError(
            "deviceId must look like GC-A7F2 and contain only A-Z and 0-9."
        )
    return DeviceIdentity(
        value,
        hardware_revision,
        None,
        f"GolfCam-Setup-{value.removeprefix('GC-')}",
    )


def save_identity(
    identity: DeviceIdentity,
    path: Path = DEFAULT_IDENTITY_PATH,
    *,
    owner: str | None = None,
) -> None:
    if path.exists():
        raise ProvisioningError(
            f"Refusing to replace existing device identity: {path}"
        )
    _persist_identity(identity, path, exclusive=True)
    if owner:
        _set_file_owner(path, owner)


def load_identity(path: Path = DEFAULT_IDENTITY_PATH) -> DeviceIdentity:
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
        identity = DeviceIdentity(
            deviceId=raw["deviceId"],
            hardwareRevision=raw["hardwareRevision"],
            role=raw.get("role"),
            setupSsid=raw["setupSsid"],
        )
    except (OSError, KeyError, TypeError, json.JSONDecodeError) as error:
        raise ProvisioningError(
            f"Device identity could not be loaded from {path}: {error}"
        ) from error
    _validate_identity(identity, path)
    return identity


def update_identity_role(
    path: Path,
    role: str | None,
) -> DeviceIdentity:
    if role not in ALLOWED_ROLES:
        raise ProvisioningError("role must be 'face', 'dtl', or null.")
    current = load_identity(path)
    updated = replace(current, role=role)
    _persist_identity(updated, path, exclusive=False)
    return updated


def _validate_identity(identity: DeviceIdentity, path: Path) -> None:
    expected_ssid = f"GolfCam-Setup-{identity.deviceId.removeprefix('GC-')}"
    if (
        not DEVICE_ID_PATTERN.fullmatch(identity.deviceId)
        or not isinstance(identity.hardwareRevision, str)
        or not identity.hardwareRevision.strip()
        or identity.setupSsid != expected_ssid
        or identity.role not in ALLOWED_ROLES
    ):
        raise ProvisioningError(f"Invalid device identity in {path}")


def _persist_identity(
    identity: DeviceIdentity,
    path: Path,
    *,
    exclusive: bool,
) -> None:
    _validate_identity(identity, path)
    _persist_json(identity.to_dict(), path, exclusive=exclusive)


def _persist_json(raw: dict[str, Any], path: Path, *, exclusive: bool) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f".{path.name}.{os.getpid()}.tmp")
    existing_ownership = None
    if os.name == "posix" and path.exists():
        existing = path.stat()
        existing_ownership = (existing.st_uid, existing.st_gid)
    try:
        with temporary.open("x", encoding="utf-8") as output:
            json.dump(raw, output, indent=2)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
        os.chmod(temporary, 0o600)
        if existing_ownership is not None:
            os.chown(temporary, *existing_ownership)
        if exclusive and path.exists():
            raise ProvisioningError(
                f"Refusing to replace existing protected file: {path}"
            )
        os.replace(temporary, path)
        try:
            directory_fd = os.open(path.parent, os.O_RDONLY)
        except OSError:
            # Windows does not support opening directories this way. Linux/Pi
            # performs the directory fsync so the rename is power-loss durable.
            directory_fd = None
        if directory_fd is not None:
            try:
                os.fsync(directory_fd)
            finally:
                os.close(directory_fd)
    finally:
        temporary.unlink(missing_ok=True)


def _set_file_owner(path: Path, owner: str) -> None:
    if os.name != "posix":
        return
    import pwd

    try:
        account = pwd.getpwnam(owner)
    except KeyError as error:
        raise ProvisioningError(f"Protected file owner does not exist: {owner}") from error
    os.chown(path, account.pw_uid, account.pw_gid)
    os.chmod(path, 0o600)
