#!/usr/bin/env python3
"""GolfCam Wi-Fi provisioning service, intentionally separate from app.py."""

from __future__ import annotations

import argparse
import hashlib
import json
import logging
import os
import re
import secrets
import subprocess
import threading
import time
import urllib.error
import urllib.request
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any, Callable, Protocol

from flask import Flask, jsonify, request
from werkzeug.serving import BaseWSGIServer, make_server


DEFAULT_IDENTITY_PATH = Path("/var/lib/golfcam/device.json")
DEFAULT_INTERFACE = "wlan0"
DEFAULT_SETUP_PROFILE = "golfcam-setup"
DEFAULT_SETUP_ADDRESS = "192.168.4.1/24"
DEVICE_ID_PATTERN = re.compile(r"^GC-[A-Z0-9]{4,32}$")
LOGGER = logging.getLogger("golfcam.provision")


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


def create_identity(device_id: str | None = None, hardware_revision: str = "prototype-pizero-w") -> DeviceIdentity:
    value = (device_id or f"GC-{secrets.token_hex(2).upper()}").strip().upper()
    if not DEVICE_ID_PATTERN.fullmatch(value):
        raise ProvisioningError("deviceId must look like GC-A7F2 and contain only A-Z and 0-9.")
    return DeviceIdentity(value, hardware_revision, None, f"GolfCam-Setup-{value.removeprefix('GC-')}")


def save_identity(identity: DeviceIdentity, path: Path = DEFAULT_IDENTITY_PATH) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        raise ProvisioningError(f"Refusing to replace existing device identity: {path}")
    temporary = path.with_name(f".{path.name}.{os.getpid()}.tmp")
    try:
        with temporary.open("x", encoding="utf-8") as output:
            json.dump(identity.to_dict(), output, indent=2)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
        os.chmod(temporary, 0o600)
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def load_identity(path: Path = DEFAULT_IDENTITY_PATH) -> DeviceIdentity:
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
        identity = DeviceIdentity(
            deviceId=raw["deviceId"], hardwareRevision=raw["hardwareRevision"],
            role=raw.get("role"), setupSsid=raw["setupSsid"],
        )
    except (OSError, KeyError, TypeError, json.JSONDecodeError) as error:
        raise ProvisioningError(f"Device identity could not be loaded from {path}: {error}") from error
    if not DEVICE_ID_PATTERN.fullmatch(identity.deviceId) or identity.setupSsid != f"GolfCam-Setup-{identity.deviceId.removeprefix('GC-')}":
        raise ProvisioningError(f"Invalid device identity in {path}")
    return identity


class CommandRunner(Protocol):
    def run(self, command: list[str], timeout: float | None = None, check: bool = True) -> subprocess.CompletedProcess[str]: ...


class SubprocessRunner:
    def run(self, command: list[str], timeout: float | None = None, check: bool = True) -> subprocess.CompletedProcess[str]:
        LOGGER.debug("Running command: %s", " ".join("<redacted>" if previous.endswith(".psk") else item for previous, item in zip([""] + command[:-1], command)))
        return subprocess.run(command, capture_output=True, text=True, timeout=timeout, check=check)


def split_escaped(line: str, separator: str = ":") -> list[str]:
    values, current, escaped = [], [], False
    for character in line:
        if escaped:
            current.append(character)
            escaped = False
        elif character == "\\":
            escaped = True
        elif character == separator:
            values.append("".join(current))
            current = []
        else:
            current.append(character)
    current.append("\\" if escaped else "")
    values.append("".join(current))
    return values


def parse_visible_networks(output: str) -> list[dict[str, Any]]:
    best: dict[str, dict[str, Any]] = {}
    for line in output.splitlines():
        fields = split_escaped(line)
        if len(fields) < 4:
            continue
        ssid = fields[0].strip()
        if not ssid:
            continue
        try:
            signal = max(0, min(100, int(fields[1])))
        except ValueError:
            signal = 0
        entry = {"ssid": ssid, "signal": signal, "security": fields[2] or "Open", "inUse": fields[3] == "*"}
        if ssid not in best or signal > best[ssid]["signal"]:
            best[ssid] = entry
    return sorted(best.values(), key=lambda item: (-item["signal"], item["ssid"].lower()))


class NetworkManager:
    def __init__(self, runner: CommandRunner, interface: str = DEFAULT_INTERFACE, setup_profile: str = DEFAULT_SETUP_PROFILE):
        self.runner, self.interface, self.setup_profile = runner, interface, setup_profile

    def wait_ready(self, timeout: int) -> None:
        self.runner.run(["nm-online", "-q", "--timeout", str(timeout)], timeout=timeout + 5, check=False)

    def active_connection(self) -> str | None:
        result = self.runner.run(["nmcli", "-t", "-f", "GENERAL.STATE,GENERAL.CONNECTION", "device", "show", self.interface], check=False)
        values = {key: value for key, value in (line.split(":", 1) for line in result.stdout.splitlines() if ":" in line)}
        if not values.get("GENERAL.STATE", "").startswith("100"):
            return None
        connection = values.get("GENERAL.CONNECTION", "").strip()
        return connection if connection and connection != "--" else None

    def has_normal_wifi(self) -> bool:
        connection = self.active_connection()
        return connection is not None and connection != self.setup_profile

    def _profile_exists(self, profile: str) -> bool:
        return self.runner.run(["nmcli", "-t", "-f", "NAME", "connection", "show", profile], check=False).returncode == 0

    def start_setup_ap(self, ssid: str, password: str) -> None:
        if len(password) < 8:
            raise ProvisioningError("The development setup WPA2 password must be at least 8 characters.")
        if not self._profile_exists(self.setup_profile):
            self.runner.run(["nmcli", "connection", "add", "type", "wifi", "ifname", self.interface, "con-name", self.setup_profile, "ssid", ssid])
        self.runner.run(["nmcli", "connection", "modify", self.setup_profile,
            "connection.autoconnect", "no", "802-11-wireless.mode", "ap", "802-11-wireless.ssid", ssid,
            "802-11-wireless-security.key-mgmt", "wpa-psk", "802-11-wireless-security.psk", password,
            "ipv4.method", "shared", "ipv4.addresses", DEFAULT_SETUP_ADDRESS, "ipv6.method", "disabled"])
        self.runner.run(["nmcli", "connection", "up", self.setup_profile, "ifname", self.interface], timeout=30)

    def stop_setup_ap(self) -> None:
        self.runner.run(["nmcli", "connection", "down", self.setup_profile], timeout=20, check=False)

    def visible_networks(self) -> list[dict[str, Any]]:
        result = self.runner.run(["nmcli", "-t", "--escape", "yes", "-f", "SSID,SIGNAL,SECURITY,IN-USE", "device", "wifi", "list", "ifname", self.interface, "--rescan", "yes"], timeout=30)
        return parse_visible_networks(result.stdout)

    @staticmethod
    def managed_profile_name(ssid: str) -> str:
        return f"golfcam-wifi-{hashlib.sha256(ssid.encode('utf-8')).hexdigest()[:12]}"

    def create_or_update_wifi(self, ssid: str, password: str) -> str:
        profile = self.managed_profile_name(ssid)
        if not self._profile_exists(profile):
            self.runner.run(["nmcli", "connection", "add", "type", "wifi", "ifname", self.interface, "con-name", profile, "ssid", ssid])
        command = ["nmcli", "connection", "modify", profile, "connection.autoconnect", "yes", "connection.autoconnect-priority", "100", "802-11-wireless.mode", "infrastructure", "802-11-wireless.ssid", ssid, "ipv4.method", "auto", "ipv6.method", "auto"]
        if password:
            command += ["802-11-wireless-security.key-mgmt", "wpa-psk", "802-11-wireless-security.psk", password]
        else:
            command += ["802-11-wireless-security.key-mgmt", "none"]
        self.runner.run(command)
        return profile

    def connect(self, profile: str, timeout: int) -> bool:
        result = self.runner.run(["nmcli", "--wait", str(timeout), "connection", "up", profile, "ifname", self.interface], timeout=timeout + 5, check=False)
        return result.returncode == 0 and self.active_connection() == profile


def validate_wifi_request(raw: Any) -> tuple[str, str]:
    if not isinstance(raw, dict):
        raise ProvisioningError("Request body must be a JSON object.")
    ssid, password = raw.get("ssid"), raw.get("password", "")
    if not isinstance(ssid, str) or not ssid.strip() or len(ssid.encode("utf-8")) > 32 or "\x00" in ssid:
        raise ProvisioningError("ssid must be a non-empty Wi-Fi name of at most 32 bytes.")
    if not isinstance(password, str) or "\x00" in password or (password and not 8 <= len(password) <= 63):
        raise ProvisioningError("password must be empty for an open network or contain 8 to 63 characters.")
    return ssid.strip(), password


def camera_is_busy(url: str = "http://127.0.0.1:8080/status") -> bool:
    try:
        with urllib.request.urlopen(url, timeout=2) as response:
            status = json.load(response)
        return bool(status.get("busy")) or status.get("state") in {"recording", "processing"}
    except (OSError, ValueError, urllib.error.URLError):
        return False


class ProvisioningController:
    def __init__(self, identity: DeviceIdentity, network: NetworkManager, setup_password: str,
                 connect_timeout: int = 35, transition_delay: float = 2.0,
                 busy_probe: Callable[[], bool] = camera_is_busy, sleep: Callable[[float], None] = time.sleep):
        self.identity, self.network, self.setup_password = identity, network, setup_password
        self.connect_timeout, self.transition_delay = connect_timeout, transition_delay
        self.busy_probe, self.sleep = busy_probe, sleep
        self.lock = threading.Lock()
        self.state = "dormant"
        self.error: str | None = None
        self.target_ssid: str | None = None

    def snapshot(self) -> dict[str, Any]:
        with self.lock:
            return {**self.identity.to_dict(), "state": self.state, "setupActive": self.state in {"setup", "credentials_received", "connection_failed"}, "error": self.error, "targetSsid": self.target_ssid}

    def enter_setup(self, error: str | None = None) -> None:
        while self.busy_probe():
            LOGGER.info("Camera is busy; deferring provisioning network transition")
            self.sleep(2)
        self.network.start_setup_ap(self.identity.setupSsid, self.setup_password)
        with self.lock:
            self.state, self.error = ("connection_failed" if error else "setup"), error

    def submit(self, ssid: str, password: str) -> None:
        with self.lock:
            if self.state not in {"setup", "connection_failed"}:
                raise ProvisioningError("Provisioning mode is not active.")
            self.state, self.error, self.target_ssid = "credentials_received", None, ssid
        profile = self.network.create_or_update_wifi(ssid, password)
        threading.Thread(target=self._connect_after_response, args=(profile,), daemon=True).start()

    def _connect_after_response(self, profile: str) -> None:
        self.sleep(self.transition_delay)
        while self.busy_probe():
            self.sleep(2)
        with self.lock:
            self.state = "connecting"
        self.network.stop_setup_ap()
        if self.network.connect(profile, self.connect_timeout):
            with self.lock:
                self.state, self.error = "connected", None
            return
        error = "Could not join the requested Wi-Fi network. Check the password and try again."
        LOGGER.warning("Wi-Fi connection failed for SSID %r; restoring setup mode", self.target_ssid)
        self.enter_setup(error)


def create_app(controller: ProvisioningController) -> Flask:
    application = Flask(__name__)

    @application.get("/provision/status")
    def status():
        return jsonify(controller.snapshot())

    @application.get("/provision/networks")
    def networks():
        if not controller.snapshot()["setupActive"]:
            return jsonify({"error": "Provisioning mode is not active."}), 404
        try:
            return jsonify({"networks": controller.network.visible_networks()})
        except (ProvisioningError, subprocess.SubprocessError) as error:
            return jsonify({"error": str(error)}), 503

    @application.post("/provision/wifi")
    def wifi():
        try:
            ssid, password = validate_wifi_request(request.get_json(silent=True))
            controller.submit(ssid, password)
        except ProvisioningError as error:
            return jsonify({"accepted": False, "error": str(error)}), 400
        return jsonify({"accepted": True, "deviceId": controller.identity.deviceId, "ssid": ssid, "state": "credentials_received"}), 202

    return application


class ApiServer:
    def __init__(self, app: Flask, host: str = "192.168.4.1", port: int = 8090):
        self.server: BaseWSGIServer = make_server(host, port, app, threaded=True)
    def serve(self) -> None:
        self.server.serve_forever()


def run_service(controller: ProvisioningController, grace_period: int, nm_ready_timeout: int) -> None:
    controller.network.wait_ready(nm_ready_timeout)
    deadline = time.monotonic() + grace_period
    while True:
        if controller.network.has_normal_wifi():
            LOGGER.info("Normal Wi-Fi is connected; provisioning remains dormant")
            return
        if time.monotonic() >= deadline:
            break
        time.sleep(2)
    controller.enter_setup()
    LOGGER.info("Setup AP %s is active at %s", controller.identity.setupSsid, DEFAULT_SETUP_ADDRESS)
    ApiServer(create_app(controller)).serve()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--identity-path", type=Path, default=Path(os.environ.get("GOLFCAM_DEVICE_IDENTITY", DEFAULT_IDENTITY_PATH)))
    parser.add_argument("--init-device-id", nargs="?", const="", help="Create persistent identity, optionally using the supplied GC-XXXX ID")
    parser.add_argument("--hardware-revision", default="prototype-pizero-w")
    args = parser.parse_args()
    logging.basicConfig(level=os.environ.get("GOLFCAM_PROVISION_LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)s %(message)s")
    if args.init_device_id is not None:
        identity = create_identity(args.init_device_id or None, args.hardware_revision)
        save_identity(identity, args.identity_path)
        print(identity.deviceId)
        return
    password = os.environ.get("GOLFCAM_SETUP_PASSWORD")
    if not password:
        raise SystemExit("GOLFCAM_SETUP_PASSWORD must be supplied by a protected environment file")
    controller = ProvisioningController(load_identity(args.identity_path), NetworkManager(SubprocessRunner()), password,
        connect_timeout=int(os.environ.get("GOLFCAM_CONNECT_TIMEOUT_SECONDS", "35")),
        transition_delay=float(os.environ.get("GOLFCAM_TRANSITION_DELAY_SECONDS", "2")))
    run_service(controller, int(os.environ.get("GOLFCAM_WIFI_GRACE_SECONDS", "45")), int(os.environ.get("GOLFCAM_NM_READY_TIMEOUT_SECONDS", "30")))


if __name__ == "__main__":
    main()
