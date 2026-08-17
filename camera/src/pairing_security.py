"""Pairing proof and durable provisioning-action primitives.

Pairing secrets never cross the HTTP boundary. The client proves knowledge with
HMAC-SHA256 over a short-lived, single-use challenge.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import threading
import time
from pathlib import Path
from typing import Any, Callable

from device_identity import PairingCredential, ProvisioningError


DEFAULT_ACTION_PATH = Path("/var/lib/golfcam/provision-action.json")
ALLOWED_ACTIONS = {"enter-setup", "factory-reset"}
ACTION_VERSION = 1
SETUP_WIFI_KEY_LABEL = b"golfcam:v1:key:setup-wifi"
MAINTENANCE_KEY_LABEL = b"golfcam:v1:key:maintenance"


def _derive_domain_key(master_secret: str, label: bytes) -> bytes:
    return hmac.new(
        master_secret.encode("utf-8"), label, hashlib.sha256
    ).digest()


def derive_setup_wifi_password(master_secret: str) -> str:
    derived = _derive_domain_key(master_secret, SETUP_WIFI_KEY_LABEL)
    return base64.urlsafe_b64encode(derived).rstrip(b"=").decode("ascii")


def derive_maintenance_key(master_secret: str) -> bytes:
    return _derive_domain_key(master_secret, MAINTENANCE_KEY_LABEL)


def pairing_proof(master_secret: str, purpose: str, device_id: str, nonce: str) -> str:
    if purpose not in ALLOWED_ACTIONS:
        raise ProvisioningError("Unsupported pairing proof purpose.")
    message = f"golfcam:v1:{purpose}:{device_id}:{nonce}".encode("utf-8")
    return hmac.new(
        derive_maintenance_key(master_secret), message, hashlib.sha256
    ).hexdigest()


class PairingChallengeStore:
    def __init__(
        self,
        ttl_seconds: int = 60,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self.ttl_seconds = ttl_seconds
        self.clock = clock
        self.lock = threading.Lock()
        self.pending: dict[str, tuple[str, str, float]] = {}

    def issue(self, purpose: str, device_id: str) -> dict[str, Any]:
        if purpose not in ALLOWED_ACTIONS:
            raise ProvisioningError("Unsupported pairing challenge purpose.")
        nonce = secrets.token_urlsafe(24)
        expires_at = self.clock() + self.ttl_seconds
        with self.lock:
            self._prune()
            if len(self.pending) >= 128:
                oldest = min(self.pending, key=lambda value: self.pending[value][2])
                self.pending.pop(oldest, None)
            self.pending[nonce] = (purpose, device_id, expires_at)
        return {
            "version": 1,
            "deviceId": device_id,
            "purpose": purpose,
            "nonce": nonce,
            "expiresAt": int(expires_at),
        }

    def verify(
        self,
        purpose: str,
        device_id: str,
        nonce: str,
        proof: str,
        credential: PairingCredential,
    ) -> bool:
        if not all(isinstance(value, str) for value in (device_id, nonce, proof)):
            return False
        with self.lock:
            issued = self.pending.pop(nonce, None)
        if issued is None:
            return False
        issued_purpose, issued_device_id, expires_at = issued
        if (
            expires_at < self.clock()
            or issued_purpose != purpose
            or issued_device_id != device_id
        ):
            return False
        expected = pairing_proof(
            credential.pairingSecret, purpose, device_id, nonce
        )
        return hmac.compare_digest(expected, proof)

    def _prune(self) -> None:
        now = self.clock()
        self.pending = {
            nonce: value
            for nonce, value in self.pending.items()
            if value[2] >= now
        }


def write_pending_action(
    action: str,
    device_id: str,
    path: Path = DEFAULT_ACTION_PATH,
) -> None:
    if action not in ALLOWED_ACTIONS:
        raise ProvisioningError("Unsupported provisioning action.")
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f".{path.name}.{os.getpid()}.tmp")
    raw = {"version": ACTION_VERSION, "action": action, "deviceId": device_id}
    try:
        with temporary.open("x", encoding="utf-8") as output:
            json.dump(raw, output, separators=(",", ":"))
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
        os.chmod(temporary, 0o600)
        os.replace(temporary, path)
        _fsync_directory(path.parent)
    finally:
        temporary.unlink(missing_ok=True)


def load_pending_action(
    path: Path = DEFAULT_ACTION_PATH,
) -> dict[str, Any] | None:
    if not path.exists():
        return None
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise ProvisioningError(f"Provisioning action could not be loaded: {error}") from error
    if (
        not isinstance(raw, dict)
        or raw.get("version") != ACTION_VERSION
        or raw.get("action") not in ALLOWED_ACTIONS
        or not isinstance(raw.get("deviceId"), str)
    ):
        raise ProvisioningError("Invalid pending provisioning action.")
    return raw


def clear_pending_action(path: Path = DEFAULT_ACTION_PATH) -> None:
    path.unlink(missing_ok=True)
    _fsync_directory(path.parent)


def _fsync_directory(path: Path) -> None:
    try:
        directory_fd = os.open(path, os.O_RDONLY)
    except OSError:
        return
    try:
        os.fsync(directory_fd)
    finally:
        os.close(directory_fd)
