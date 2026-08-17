import secrets
import json
import os
import stat
import sys
from pathlib import Path

import pytest


CAMERA_DIRECTORY = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(CAMERA_DIRECTORY / "src"))
os.environ.setdefault("GOLFCAM_CONFIG", str(CAMERA_DIRECTORY / "config" / "default.json"))

import app as app_module
import device_identity
import pairing_security
import provision


def save_pairing(path: Path):
    credential = device_identity.create_pairing_credential()
    device_identity.save_pairing_credential(credential, path, owner=None)
    return credential


def test_pairing_secret_is_unique_qr_safe_and_separate_from_identity(tmp_path):
    identity_path = tmp_path / "device.json"
    pairing_path = tmp_path / "pairing.json"
    identity = device_identity.create_identity("GC-A001")
    device_identity.save_identity(identity, identity_path)
    first = save_pairing(pairing_path)
    second = device_identity.create_pairing_credential()

    assert first != second
    assert len(first.pairingSecret) == 32
    assert first.pairingSecret not in identity_path.read_text(encoding="utf-8")
    assert "pairingSecret" not in json.loads(identity_path.read_text(encoding="utf-8"))
    if os.name == "posix":
        assert stat.S_IMODE(pairing_path.stat().st_mode) == 0o600


def test_pairing_initialization_refuses_accidental_overwrite(tmp_path):
    path = tmp_path / "pairing.json"
    original = save_pairing(path)
    with pytest.raises(device_identity.ProvisioningError, match="Refusing to replace"):
        device_identity.save_pairing_credential(
            device_identity.create_pairing_credential(), path, owner=None
        )
    assert device_identity.load_pairing_credential(path) == original


def test_pairing_uri_is_versioned_platform_neutral_and_machine_readable(tmp_path):
    identity = device_identity.create_identity("GC-A001")
    credential = device_identity.create_pairing_credential()
    uri = device_identity.pairing_uri(identity, credential)
    assert uri.startswith("golfcam://pair?v=1&product=GolfCam&id=GC-A001&")
    assert "ssid=GolfCam-Setup-A001" in uri
    assert f"secret={credential.pairingSecret}" in uri


def test_production_requires_pairing_and_development_fallback_is_explicit(tmp_path):
    generated_passphrase = secrets.token_urlsafe(18)
    missing = tmp_path / "missing.json"
    with pytest.raises(provision.ProvisioningError, match="fallback is disabled"):
        provision.resolve_setup_password(
            missing, {"GOLFCAM_SETUP_PASSWORD": generated_passphrase}
        )
    assert provision.resolve_setup_password(missing, {
        "GOLFCAM_ALLOW_DEVELOPMENT_SETUP_PASSWORD": "true",
        "GOLFCAM_SETUP_PASSWORD": generated_passphrase,
    }) == generated_passphrase


def test_hostapd_uses_per_device_secret_without_logging_it(tmp_path, caplog):
    pairing_path = tmp_path / "pairing.json"
    credential = save_pairing(pairing_path)
    assert provision.resolve_setup_password(pairing_path, {}) == credential.pairingSecret
    caplog.set_level("DEBUG")
    assert credential.pairingSecret not in caplog.text


def test_role_change_preserves_pairing_credential(tmp_path):
    identity_path = tmp_path / "device.json"
    pairing_path = tmp_path / "pairing.json"
    device_identity.save_identity(device_identity.create_identity("GC-A001"), identity_path)
    original = save_pairing(pairing_path)
    device_identity.update_identity_role(identity_path, "face")
    assert device_identity.load_pairing_credential(pairing_path) == original


class ProfileRunner:
    def __init__(self):
        self.commands = []

    def run(self, command, timeout=None, check=True):
        import subprocess
        self.commands.append(command)
        output = (
            "golfcam-wifi-one:owned-uuid:802-11-wireless\n"
            "FibreBox:unrelated-uuid:802-11-wireless\n"
            "golfcam-wifi-vpn:vpn-uuid:vpn\n"
        ) if "NAME,UUID,TYPE" in command else ""
        return subprocess.CompletedProcess(command, 0, output, "")


def test_factory_reset_profile_cleanup_deletes_only_golfcam_owned_wifi():
    runner = ProfileRunner()
    deleted = provision.NetworkManager(runner).delete_golfcam_profiles()
    assert deleted == ["golfcam-wifi-one"]
    deletes = [command for command in runner.commands if "delete" in command]
    assert deletes == [["nmcli", "connection", "delete", "uuid", "owned-uuid"]]


def test_authenticated_setup_rejects_wrong_proof_and_replay(tmp_path):
    identity_path = tmp_path / "device.json"
    pairing_path = tmp_path / "pairing.json"
    action_path = tmp_path / "action.json"
    identity = device_identity.create_identity("GC-A001")
    device_identity.save_identity(identity, identity_path)
    credential = save_pairing(pairing_path)

    originals = (
        app_module.IDENTITY_PATH,
        app_module.PAIRING_PATH,
        app_module.PROVISION_ACTION_PATH,
        app_module.DEVICE_IDENTITY,
        app_module.pairing_challenges,
    )
    app_module.IDENTITY_PATH = identity_path
    app_module.PAIRING_PATH = pairing_path
    app_module.PROVISION_ACTION_PATH = action_path
    app_module.DEVICE_IDENTITY = identity
    app_module.pairing_challenges = pairing_security.PairingChallengeStore()
    client = app_module.app.test_client()
    try:
        public_payloads = [
            client.get("/device").get_data(as_text=True),
            client.get("/health").get_data(as_text=True),
            client.get("/status").get_data(as_text=True),
        ]
        assert all(credential.pairingSecret not in payload for payload in public_payloads)

        challenge = client.get("/provision/challenge?purpose=enter-setup").json
        bad = client.post("/provision/enter-setup", json={
            "deviceId": identity.deviceId,
            "nonce": challenge["nonce"],
            "proof": "0" * 64,
        })
        assert bad.status_code == 403

        # The failed proof consumes the nonce, preventing online replay attempts.
        proof = pairing_security.pairing_proof(
            credential.pairingSecret, "enter-setup", identity.deviceId, challenge["nonce"]
        )
        replay = client.post("/provision/enter-setup", json={
            "deviceId": identity.deviceId,
            "nonce": challenge["nonce"],
            "proof": proof,
        })
        assert replay.status_code == 403

        challenge = client.get("/provision/challenge?purpose=enter-setup").json
        accepted = client.post("/provision/enter-setup", json={
            "deviceId": identity.deviceId,
            "nonce": challenge["nonce"],
            "proof": pairing_security.pairing_proof(
                credential.pairingSecret,
                "enter-setup",
                identity.deviceId,
                challenge["nonce"],
            ),
        })
        assert accepted.status_code == 202
        assert credential.pairingSecret not in accepted.get_data(as_text=True)
        assert pairing_security.load_pending_action(action_path)["action"] == "enter-setup"

        with app_module.state_lock:
            previous_state = app_module.camera_state["state"]
            app_module.camera_state["state"] = "recording"
        try:
            challenge = client.get("/provision/challenge?purpose=factory-reset").json
            busy = client.post("/provision/factory-reset", json={
                "deviceId": identity.deviceId,
                "nonce": challenge["nonce"],
                "proof": pairing_security.pairing_proof(
                    credential.pairingSecret,
                    "factory-reset",
                    identity.deviceId,
                    challenge["nonce"],
                ),
            })
            assert busy.status_code == 409
            assert pairing_security.load_pending_action(action_path)["action"] == "enter-setup"
        finally:
            with app_module.state_lock:
                app_module.camera_state["state"] = previous_state
    finally:
        (
            app_module.IDENTITY_PATH,
            app_module.PAIRING_PATH,
            app_module.PROVISION_ACTION_PATH,
            app_module.DEVICE_IDENTITY,
            app_module.pairing_challenges,
        ) = originals
