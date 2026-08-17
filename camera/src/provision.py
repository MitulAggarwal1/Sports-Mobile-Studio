#!/usr/bin/env python3
"""GolfCam Wi-Fi provisioning service, intentionally separate from app.py."""

from __future__ import annotations

import argparse
import hashlib
import json
import logging
import os
import re
import signal
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Mapping, Protocol

from flask import Flask, jsonify, request
from werkzeug.serving import BaseWSGIServer, make_server

from device_identity import (
    DEFAULT_IDENTITY_PATH,
    DEFAULT_PAIRING_PATH,
    DeviceIdentity,
    ProvisioningError,
    create_pairing_credential,
    create_identity,
    load_identity,
    load_pairing_credential,
    pairing_uri,
    save_pairing_credential,
    save_identity,
    update_identity_role,
)
from pairing_security import (
    DEFAULT_ACTION_PATH,
    clear_pending_action,
    derive_setup_wifi_password,
    load_pending_action,
)


DEFAULT_INTERFACE = "wlan0"
DEFAULT_SETUP_ADDRESS = "192.168.4.1/24"
DEFAULT_SETUP_IP = "192.168.4.1"
DEFAULT_RUNTIME_DIRECTORY = Path("/run/golfcam-provision")
LOGGER = logging.getLogger("golfcam.provision")


class SetupStartupError(ProvisioningError):
    """Setup AP could not start after wlan0 was safely returned to NetworkManager."""


@dataclass(frozen=True)
class SavedWifiProfile:
    name: str
    uuid: str
    priority: int


class CommandRunner(Protocol):
    def run(self, command: list[str], timeout: float | None = None, check: bool = True) -> subprocess.CompletedProcess[str]: ...


class SubprocessRunner:
    def run(self, command: list[str], timeout: float | None = None, check: bool = True) -> subprocess.CompletedProcess[str]:
        LOGGER.debug("Running command: %s", " ".join("<redacted>" if previous.endswith(".psk") else item for previous, item in zip([""] + command[:-1], command)))
        return subprocess.run(command, capture_output=True, text=True, timeout=timeout, check=check)


class RunningProcess(Protocol):
    pid: int
    def poll(self) -> int | None: ...
    def terminate(self) -> None: ...
    def wait(self, timeout: float | None = None) -> int: ...
    def kill(self) -> None: ...


class ProcessLauncher(Protocol):
    def start(self, command: list[str]) -> RunningProcess: ...


class SubprocessLauncher:
    def start(self, command: list[str]) -> subprocess.Popen[str]:
        LOGGER.info("Starting setup component: %s", command[0])
        # Inherit stdout/stderr so hostapd and dnsmasq diagnostics reach journald.
        return subprocess.Popen(
            _parent_death_wrapped_command(command, os.getpid()),
            text=True,
            start_new_session=True,
        )


_PARENT_DEATH_WRAPPER = (
    "import ctypes,os,signal,sys;"
    "parent=int(sys.argv[1]);"
    "libc=ctypes.CDLL(None,use_errno=True);"
    "result=libc.prctl(1,signal.SIGTERM,0,0,0);"  # PR_SET_PDEATHSIG
    "result == 0 or sys.exit(126);"
    "os.getppid() == parent or os.kill(os.getpid(),signal.SIGTERM);"
    "os.execvp(sys.argv[2],sys.argv[2:])"
)


def _parent_death_wrapped_command(command: list[str], parent_pid: int) -> list[str]:
    """Arm PDEATHSIG in an exec wrapper without unsafe parent preexec hooks."""
    return [sys.executable, "-c", _PARENT_DEATH_WRAPPER, str(parent_pid), *command]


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
    def __init__(
        self,
        runner: CommandRunner,
        interface: str = DEFAULT_INTERFACE,
        reacquire_timeout: int = 15,
        reconnect_timeout: int = 15,
        recovery_attempts: int = 2,
        max_recovery_profiles: int = 5,
        sleep: Callable[[float], None] = time.sleep,
    ):
        if reacquire_timeout < 0 or reconnect_timeout <= 0:
            raise ProvisioningError("NetworkManager recovery timeouts must be positive.")
        if recovery_attempts <= 0 or max_recovery_profiles <= 0:
            raise ProvisioningError("NetworkManager recovery limits must be positive.")
        self.runner, self.interface = runner, interface
        self.reacquire_timeout = reacquire_timeout
        self.reconnect_timeout = reconnect_timeout
        self.recovery_attempts = recovery_attempts
        self.max_recovery_profiles = max_recovery_profiles
        self.sleep = sleep

    def wait_ready(self, timeout: int) -> None:
        self.runner.run(["nm-online", "-q", "--timeout", str(timeout)], timeout=timeout + 5, check=False)

    def active_connection(self) -> str | None:
        state, connection = self.device_state()
        if state != 100:
            return None
        return connection if connection and connection != "--" else None

    def device_state(self) -> tuple[int | None, str | None]:
        result = self.runner.run(
            ["nmcli", "-t", "-f", "GENERAL.STATE,GENERAL.CONNECTION", "device", "show", self.interface],
            check=False,
        )
        values = {
            key: value
            for key, value in (
                line.split(":", 1) for line in result.stdout.splitlines() if ":" in line
            )
        }
        state_text = values.get("GENERAL.STATE", "")
        match = re.match(r"(\d+)", state_text)
        connection = values.get("GENERAL.CONNECTION", "").strip() or None
        return (int(match.group(1)) if match else None), connection

    def has_normal_wifi(self) -> bool:
        return self.active_connection() is not None

    def _profile_exists(self, profile: str) -> bool:
        return self.runner.run(["nmcli", "-t", "-f", "NAME", "connection", "show", profile], check=False).returncode == 0

    def visible_networks(self) -> list[dict[str, Any]]:
        result = self.runner.run(["nmcli", "-t", "--escape", "yes", "-f", "SSID,SIGNAL,SECURITY,IN-USE", "device", "wifi", "list", "ifname", self.interface, "--rescan", "yes"], timeout=30)
        return parse_visible_networks(result.stdout)

    def relinquish(self) -> None:
        # Disconnect first, then make ownership explicit so autoactivation cannot
        # race hostapd for the single wlan0 radio.
        self.runner.run(["nmcli", "device", "disconnect", self.interface], timeout=20, check=False)
        self.runner.run(["nmcli", "device", "set", self.interface, "managed", "no"])

    def reclaim(self) -> None:
        self.runner.run(["nmcli", "device", "set", self.interface, "managed", "yes"])

    def prepare_managed_client(self, reset_ownership: bool = False) -> str | None:
        if reset_ownership:
            self.runner.run(
                ["nmcli", "device", "set", self.interface, "managed", "no"],
                check=False,
            )
            self.sleep(1)
        # Remove every externally-created AP address/route before NetworkManager
        # is allowed to construct a fresh client-mode applied connection.
        self.runner.run(["ip", "address", "flush", "dev", self.interface], check=False)
        self.runner.run(["ip", "route", "flush", "dev", self.interface], check=False)
        self.runner.run(["ip", "-6", "route", "flush", "dev", self.interface], check=False)
        self.runner.run(["ip", "link", "set", self.interface, "down"], check=False)
        self.sleep(1)
        self.runner.run(["ip", "link", "set", self.interface, "up"])
        LOGGER.info("Returning %s to NetworkManager", self.interface)
        self.reclaim()
        self.runner.run(["nmcli", "connection", "reload"], check=False)
        return self.wait_for_reacquisition()

    def wait_for_reacquisition(self) -> str | None:
        LOGGER.info("Waiting for NetworkManager to reacquire %s", self.interface)
        for _ in range(self.reacquire_timeout + 1):
            state, connection = self.device_state()
            if state == 100 and connection and connection != "--":
                return connection
            # 30 is disconnected/managed and ready for explicit activation.
            if state == 30 or (state is not None and state >= 110):
                return None
            self.sleep(1)
        state, connection = self.device_state()
        LOGGER.warning(
            "NetworkManager reacquisition timed out: state=%s connection=%s",
            state, connection or "none",
        )
        return None

    def saved_autoconnect_profiles(self) -> list[SavedWifiProfile]:
        result = self.runner.run([
            "nmcli", "-t", "--escape", "yes", "-f",
            "NAME,UUID,TYPE,AUTOCONNECT,AUTOCONNECT-PRIORITY",
            "connection", "show",
        ], check=False)
        profiles: list[SavedWifiProfile] = []
        for line in result.stdout.splitlines():
            fields = split_escaped(line)
            if len(fields) < 5:
                continue
            name, uuid, connection_type, autoconnect, priority_text = fields[:5]
            if connection_type not in {"wifi", "802-11-wireless", "wireless"}:
                continue
            if autoconnect.lower() not in {"yes", "true"} or not uuid:
                continue
            try:
                priority = int(priority_text or "0")
            except ValueError:
                priority = 0
            profiles.append(SavedWifiProfile(name, uuid, priority))
        return sorted(profiles, key=lambda profile: (-profile.priority, profile.name.lower()))

    def recover_normal_wifi(self) -> str:
        last_state: int | None = None
        last_connection: str | None = None
        for attempt in range(1, self.recovery_attempts + 1):
            LOGGER.info(
                "Normal Wi-Fi recovery attempt %d of %d",
                attempt, self.recovery_attempts,
            )
            connected = self.prepare_managed_client(reset_ownership=attempt > 1)
            if connected:
                LOGGER.info("Normal Wi-Fi restored: %s", connected)
                return connected
            for profile in self.saved_autoconnect_profiles()[:self.max_recovery_profiles]:
                LOGGER.info("Attempting saved Wi-Fi reconnection: %s", profile.name)
                self.runner.run([
                    "nmcli", "--wait", str(self.reconnect_timeout),
                    "connection", "up", "uuid", profile.uuid,
                    "ifname", self.interface,
                ], timeout=self.reconnect_timeout + 5, check=False)
                connected = self.active_connection()
                if connected:
                    LOGGER.info("Normal Wi-Fi restored: %s", connected)
                    return connected
            last_state, last_connection = self.device_state()
            if last_state == 100 and last_connection and last_connection != "--":
                LOGGER.info("Normal Wi-Fi restored: %s", last_connection)
                return last_connection
            LOGGER.warning(
                "Normal Wi-Fi recovery attempt %d failed: state=%s connection=%s",
                attempt, last_state, last_connection or "none",
            )
            if attempt < self.recovery_attempts:
                self.sleep(2)
        raise ProvisioningError(
            "Normal Wi-Fi recovery failed after "
            f"{self.recovery_attempts} attempts "
            f"(state={last_state}, connection={last_connection or 'none'})."
        )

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

    def delete_golfcam_profiles(self) -> list[str]:
        result = self.runner.run([
            "nmcli", "-t", "--escape", "yes", "-f", "NAME,UUID,TYPE",
            "connection", "show",
        ], check=False)
        deleted: list[str] = []
        for line in result.stdout.splitlines():
            fields = split_escaped(line)
            if len(fields) < 3:
                continue
            name, uuid, connection_type = fields[:3]
            if (
                name.startswith("golfcam-wifi-")
                and uuid
                and connection_type in {"wifi", "802-11-wireless", "wireless"}
            ):
                self.runner.run(
                    ["nmcli", "connection", "delete", "uuid", uuid],
                    check=False,
                )
                deleted.append(name)
        LOGGER.info("Removed %d GolfCam-owned Wi-Fi profile(s)", len(deleted))
        return deleted

    def connect(self, profile: str, timeout: int) -> bool:
        result = self.runner.run(["nmcli", "--wait", str(timeout), "connection", "up", profile, "ifname", self.interface], timeout=timeout + 5, check=False)
        return result.returncode == 0 and self.active_connection() == profile


class SetupAccessPoint:
    """Owns temporary hostapd/dnsmasq processes and setup interface addressing."""

    def __init__(
        self,
        runner: CommandRunner,
        launcher: ProcessLauncher,
        interface: str = DEFAULT_INTERFACE,
        runtime_directory: Path = DEFAULT_RUNTIME_DIRECTORY,
        country_code: str = "CH",
        channel: int = 6,
        startup_delay: float = 1.0,
        health_attempts: int = 10,
        sleep: Callable[[float], None] = time.sleep,
    ):
        if not re.fullmatch(r"[A-Z]{2}", country_code):
            raise ProvisioningError("GOLFCAM_WIFI_COUNTRY must be a two-letter uppercase country code.")
        if channel not in range(1, 14):
            raise ProvisioningError("GOLFCAM_SETUP_CHANNEL must be a 2.4 GHz channel from 1 to 13.")
        if startup_delay < 0 or health_attempts <= 0:
            raise ProvisioningError("AP health-check timing must be positive.")
        self.runner, self.launcher = runner, launcher
        self.interface, self.runtime_directory = interface, runtime_directory
        self.country_code, self.channel = country_code, channel
        self.startup_delay, self.health_attempts, self.sleep = startup_delay, health_attempts, sleep
        self.hostapd_process: RunningProcess | None = None
        self.dnsmasq_process: RunningProcess | None = None

    @property
    def active(self) -> bool:
        return (
            self.hostapd_process is not None and self.hostapd_process.poll() is None
            and self.dnsmasq_process is not None and self.dnsmasq_process.poll() is None
        )

    def start(self, ssid: str, password: str) -> None:
        if not 8 <= len(password) <= 63 or any(ord(character) not in range(32, 127) for character in password):
            raise ProvisioningError("The setup WPA2 password must contain 8 to 63 printable ASCII characters.")
        if "\n" in ssid or "\r" in ssid:
            raise ProvisioningError("Setup SSID must not contain newlines.")
        if self.active:
            return
        self.stop()
        self.runtime_directory.mkdir(parents=True, exist_ok=True)
        os.chmod(self.runtime_directory, 0o700)
        hostapd_path = self.runtime_directory / "hostapd.conf"
        dnsmasq_path = self.runtime_directory / "dnsmasq.conf"
        try:
            self._write_private(hostapd_path, self._hostapd_config(ssid, password))
            self._write_private(dnsmasq_path, self._dnsmasq_config())
            self.runner.run(["ip", "link", "set", self.interface, "up"])
            self.runner.run(["ip", "address", "replace", DEFAULT_SETUP_ADDRESS, "dev", self.interface])
            self.dnsmasq_process = self.launcher.start([
                "dnsmasq", "--keep-in-foreground", f"--conf-file={dnsmasq_path}",
                f"--pid-file={self.runtime_directory / 'dnsmasq.pid'}",
            ])
            self.sleep(self.startup_delay)
            self._require_running(self.dnsmasq_process, "dnsmasq")
            self.hostapd_process = self.launcher.start([
                "hostapd", "-P", str(self.runtime_directory / "hostapd.pid"), str(hostapd_path),
            ])
            self._wait_for_hostapd()
        except Exception:
            self.stop()
            raise

    def stop(self) -> None:
        if self.hostapd_process is not None or self.dnsmasq_process is not None:
            LOGGER.info("Stopping setup access point")
        self._stop_process(self.hostapd_process, "hostapd")
        self.hostapd_process = None
        self._stop_process(self.dnsmasq_process, "dnsmasq")
        self.dnsmasq_process = None
        self._stop_recorded_process("hostapd")
        self._stop_recorded_process("dnsmasq")
        self.runner.run(["ip", "address", "del", DEFAULT_SETUP_ADDRESS, "dev", self.interface], check=False)
        for name in (
            "hostapd.pid", "dnsmasq.pid", "dnsmasq.leases",
            "hostapd.conf", "dnsmasq.conf",
        ):
            (self.runtime_directory / name).unlink(missing_ok=True)
        control_directory = self.runtime_directory / "hostapd-control"
        if control_directory.is_dir():
            for entry in control_directory.iterdir():
                entry.unlink(missing_ok=True)
            control_directory.rmdir()

    def has_runtime_state(self) -> bool:
        names = (
            "hostapd.pid", "dnsmasq.pid", "dnsmasq.leases",
            "hostapd.conf", "dnsmasq.conf", "hostapd-control", "handoff.pending",
        )
        if any((self.runtime_directory / name).exists() for name in names):
            return True
        result = self.runner.run(
            ["ip", "address", "show", "dev", self.interface], check=False
        )
        return DEFAULT_SETUP_ADDRESS in result.stdout

    def _hostapd_config(self, ssid: str, password: str) -> str:
        return f"""interface={self.interface}
driver=nl80211
country_code={self.country_code}
ssid={ssid}
hw_mode=g
channel={self.channel}
ieee80211n=1
wmm_enabled=1
auth_algs=1
ignore_broadcast_ssid=0
wpa=2
wpa_passphrase={password}
wpa_key_mgmt=WPA-PSK
rsn_pairwise=CCMP
ctrl_interface={self.runtime_directory / 'hostapd-control'}
"""

    def _dnsmasq_config(self) -> str:
        return f"""interface={self.interface}
bind-dynamic
dhcp-authoritative
dhcp-leasefile={(self.runtime_directory / 'dnsmasq.leases').as_posix()}
dhcp-range=192.168.4.10,192.168.4.50,255.255.255.0,12h
dhcp-option=3,{DEFAULT_SETUP_IP}
dhcp-option=6,{DEFAULT_SETUP_IP}
no-resolv
address=/#/{DEFAULT_SETUP_IP}
domain-needed
bogus-priv
log-dhcp
"""

    @staticmethod
    def _write_private(path: Path, content: str) -> None:
        path.write_text(content, encoding="utf-8")
        os.chmod(path, 0o600)

    @staticmethod
    def _require_running(process: RunningProcess, name: str) -> None:
        return_code = process.poll()
        if return_code is not None:
            raise ProvisioningError(f"{name} exited during setup startup with status {return_code}.")

    def _wait_for_hostapd(self) -> None:
        for _ in range(self.health_attempts):
            self.sleep(self.startup_delay)
            self._require_running(self.hostapd_process, "hostapd")  # type: ignore[arg-type]
            result = self.runner.run([
                "hostapd_cli", "-p", str(self.runtime_directory / "hostapd-control"),
                "-i", self.interface, "ping",
            ], check=False)
            if result.returncode == 0 and "PONG" in result.stdout:
                return
        raise ProvisioningError("hostapd did not report AP readiness before the startup timeout.")

    @staticmethod
    def _stop_process(process: RunningProcess | None, name: str) -> None:
        if process is None or process.poll() is not None:
            return
        LOGGER.info("Stopping setup component: %s", name)
        SetupAccessPoint._signal_process_group(process, signal.SIGTERM)
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            SetupAccessPoint._signal_process_group(process, signal.SIGKILL)
            process.wait(timeout=2)

    @staticmethod
    def _signal_process_group(process: RunningProcess, child_signal: int) -> None:
        pid = getattr(process, "pid", None)
        if pid is None:
            if child_signal == signal.SIGTERM:
                process.terminate()
            else:
                process.kill()
            return
        try:
            os.killpg(os.getpgid(pid), child_signal)
        except ProcessLookupError:
            return
        except OSError:
            if child_signal == signal.SIGTERM:
                process.terminate()
            else:
                process.kill()

    def _stop_recorded_process(self, name: str) -> None:
        pid_path = self.runtime_directory / f"{name}.pid"
        try:
            pid = int(pid_path.read_text(encoding="utf-8").strip())
            command_line = Path(f"/proc/{pid}/cmdline").read_bytes()
        except (FileNotFoundError, PermissionError, ValueError, OSError):
            return
        if name.encode() not in command_line.split(b"\0", 1)[0]:
            LOGGER.warning("Ignoring stale %s PID file that does not match its process", name)
            return
        try:
            os.killpg(os.getpgid(pid), signal.SIGTERM)
        except ProcessLookupError:
            return
        except OSError as error:
            LOGGER.warning("Could not terminate stale %s process group: %s", name, error)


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


def resolve_setup_password(
    pairing_path: Path,
    environment: Mapping[str, str] = os.environ,
) -> str:
    try:
        master_secret = load_pairing_credential(pairing_path).pairingSecret
        return derive_setup_wifi_password(master_secret)
    except ProvisioningError as pairing_error:
        allow_development = environment.get(
            "GOLFCAM_ALLOW_DEVELOPMENT_SETUP_PASSWORD", ""
        ).lower() in {"1", "true", "yes"}
        password = environment.get("GOLFCAM_SETUP_PASSWORD") if allow_development else None
        if not password:
            raise ProvisioningError(
                "A per-device pairing credential is required; development fallback is disabled"
            ) from pairing_error
        LOGGER.warning("Using explicitly enabled development setup credential fallback")
        return password


class ProvisioningController:
    def __init__(self, identity: DeviceIdentity, network: NetworkManager, access_point: SetupAccessPoint, setup_password: str,
                 connect_timeout: int = 35, transition_delay: float = 2.0,
                 busy_probe: Callable[[], bool] = camera_is_busy, sleep: Callable[[float], None] = time.sleep):
        self.identity, self.network, self.access_point, self.setup_password = identity, network, access_point, setup_password
        self.connect_timeout, self.transition_delay = connect_timeout, transition_delay
        self.busy_probe, self.sleep = busy_probe, sleep
        self.lock = threading.Lock()
        self.state = "dormant"
        self.error: str | None = None
        self.target_ssid: str | None = None
        self.cached_networks: list[dict[str, Any]] = []
        self.fatal_failure = False
        self.fatal_callback: Callable[[], None] = lambda: None

    def snapshot(self) -> dict[str, Any]:
        with self.lock:
            return {
                **self.identity.to_dict(), "state": self.state,
                "setupActive": self.state in {"setup", "credentials_received", "connection_failed"},
                "error": self.error, "targetSsid": self.target_ssid,
                "networkScanMode": "pre_ap_cache", "manualSsidSupported": True,
            }

    def visible_networks(self) -> list[dict[str, Any]]:
        with self.lock:
            return [dict(network) for network in self.cached_networks]

    def enter_setup(self, error: str | None = None) -> None:
        while self.busy_probe():
            LOGGER.info("Camera is busy; deferring provisioning network transition")
            self.sleep(2)
        # A single Pi Zero W radio cannot be assumed to scan safely while hostapd
        # is active. Cache a best-effort scan while NetworkManager still owns it.
        try:
            cached_networks = self.network.visible_networks()
        except (ProvisioningError, subprocess.SubprocessError):
            LOGGER.warning("Pre-AP Wi-Fi scan failed; Android manual SSID entry remains available")
            cached_networks = []
        try:
            self.network.relinquish()
            self.access_point.start(self.identity.setupSsid, self.setup_password)
        except Exception as failure:
            try:
                self.access_point.stop()
            finally:
                self._restore_network_manager()
            raise SetupStartupError(f"Setup AP startup failed: {failure}") from failure
        with self.lock:
            self.cached_networks = cached_networks
            self.state, self.error = ("connection_failed" if error else "setup"), error

    def submit(self, ssid: str, password: str) -> None:
        with self.lock:
            if self.state not in {"setup", "connection_failed"}:
                raise ProvisioningError("Provisioning mode is not active.")
            self.state, self.error, self.target_ssid = "credentials_received", None, ssid
        threading.Thread(target=self._connect_after_response, args=(ssid, password), daemon=True).start()

    def _connect_after_response(self, ssid: str, password: str) -> None:
        self.sleep(self.transition_delay)
        while self.busy_probe():
            self.sleep(2)
        with self.lock:
            self.state = "connecting"
        try:
            self.access_point.stop()
            already_connected = self.network.prepare_managed_client()
            profile = self.network.create_or_update_wifi(ssid, password)
            if already_connected == profile or self.network.connect(profile, self.connect_timeout):
                with self.lock:
                    self.state, self.error = "connected", None
                return
            error = "Could not join the requested Wi-Fi network. Check the password and try again."
        except Exception as failure:
            LOGGER.error("Customer Wi-Fi activation failed; restoring setup mode: %s", type(failure).__name__)
            error = "Customer Wi-Fi activation failed. Reconnect to setup and try again."
        LOGGER.warning("Wi-Fi connection failed for SSID %r; restoring setup mode", self.target_ssid)
        try:
            self.enter_setup(error)
        except Exception as failure:
            LOGGER.error("Setup AP recovery failed: %s", type(failure).__name__)
            with self.lock:
                self.state = "setup_failed"
                self.error = "Setup network recovery failed; the provisioning service will restart."
                self.fatal_failure = True
            self.fatal_callback()

    def shutdown(self) -> None:
        # The API is already leaving service: remove the AP immediately so a
        # discoverable setup network can never outlive its provisioning API.
        runtime_directory = getattr(self.access_point, "runtime_directory", None)
        handoff_marker = (
            runtime_directory / "handoff.pending"
            if runtime_directory is not None else None
        )
        if handoff_marker is not None:
            try:
                handoff_marker.write_text(
                    "networkmanager recovery pending\n", encoding="utf-8"
                )
                os.chmod(handoff_marker, 0o600)
            except OSError as error:
                LOGGER.warning("Could not write provisioning handoff marker: %s", error)
        self.access_point.stop()
        try:
            while self.busy_probe():
                LOGGER.info("Camera is busy; deferring provisioning service shutdown handoff")
                self.sleep(2)
        finally:
            self._restore_network_manager()
        if handoff_marker is not None:
            handoff_marker.unlink(missing_ok=True)

    def _restore_network_manager(self) -> None:
        self.network.recover_normal_wifi()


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
            return jsonify({
                "networks": controller.visible_networks(),
                "scanMode": "pre_ap_cache",
                "manualSsidSupported": True,
            })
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
    def __init__(self, app: Flask, host: str = DEFAULT_SETUP_IP, port: int = 8090):
        self.server: BaseWSGIServer = make_server(host, port, app, threaded=True)
    def serve(
        self,
        duration_seconds: int | None = None,
        timeout_guard: Callable[[], bool] = lambda: True,
    ) -> None:
        timer: threading.Timer | None = None
        if duration_seconds is not None:
            def timeout_shutdown() -> None:
                if timeout_guard():
                    self.shutdown()
            timer = threading.Timer(duration_seconds, timeout_shutdown)
            timer.daemon = True
            timer.start()
        try:
            self.server.serve_forever()
        finally:
            if timer is not None:
                timer.cancel()
    def shutdown(self) -> None:
        self.server.shutdown()


def run_service(
    controller: ProvisioningController,
    grace_period: int,
    nm_ready_timeout: int,
    force_setup: bool = False,
    setup_duration_seconds: int | None = None,
    action_path: Path | None = None,
    factory_reset: bool = False,
) -> None:
    controller.network.wait_ready(nm_ready_timeout)
    if factory_reset:
        controller.network.delete_golfcam_profiles()
    if force_setup:
        LOGGER.info("Explicit setup transition requested; temporarily leaving normal Wi-Fi")
    else:
        deadline = time.monotonic() + grace_period
        while True:
            if controller.network.has_normal_wifi():
                LOGGER.info("Normal Wi-Fi is connected; provisioning remains dormant")
                return
            if time.monotonic() >= deadline:
                break
            time.sleep(2)
    cleanup_required = True
    try:
        try:
            controller.enter_setup()
        except SetupStartupError as error:
            # enter_setup already stopped partial AP resources and restored NM.
            cleanup_required = False
            if action_path is not None and action_path.exists():
                LOGGER.error(
                    "Setup AP startup failed for durable action (%s); normal Wi-Fi was "
                    "restored, the action marker is retained, and automatic retry "
                    "is suppressed until explicit service restart or a later boot",
                    error,
                )
                return
            raise
        LOGGER.info(
            "Setup AP %s is active at %s",
            controller.identity.setupSsid,
            DEFAULT_SETUP_ADDRESS,
        )
        # Server construction belongs inside the same lifetime as the AP. A bind
        # failure must never leave hostapd/dnsmasq alive without port 8090.
        server = ApiServer(create_app(controller))
        controller.fatal_callback = server.shutdown
        if action_path is not None:
            clear_pending_action(action_path)
        server.serve(
            setup_duration_seconds,
            timeout_guard=lambda: controller.snapshot()["state"] in {
                "setup", "connection_failed"
            },
        )
    finally:
        if cleanup_required:
            controller.shutdown()
    if controller.fatal_failure:
        raise ProvisioningError("Setup AP recovery failed; requesting service restart.")


def cleanup_stale_service_state(
    access_point: SetupAccessPoint,
    network: NetworkManager,
) -> bool:
    """Systemd post-stop safety net for abrupt parent loss, including SIGKILL."""
    if not access_point.has_runtime_state():
        return False
    LOGGER.warning("Cleaning stale provisioning access-point state")
    try:
        access_point.stop()
    finally:
        network.recover_normal_wifi()
    (access_point.runtime_directory / "handoff.pending").unlink(missing_ok=True)
    return True


def install_termination_handlers() -> None:
    def terminate_service(signum: int, frame: Any) -> None:
        raise SystemExit(0)
    signal.signal(signal.SIGTERM, terminate_service)
    signal.signal(signal.SIGINT, terminate_service)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--identity-path", type=Path, default=Path(os.environ.get("GOLFCAM_DEVICE_IDENTITY", DEFAULT_IDENTITY_PATH)))
    parser.add_argument("--pairing-path", type=Path, default=Path(os.environ.get("GOLFCAM_PAIRING_CREDENTIAL", DEFAULT_PAIRING_PATH)))
    parser.add_argument("--action-path", type=Path, default=Path(os.environ.get("GOLFCAM_PROVISION_ACTION", DEFAULT_ACTION_PATH)))
    parser.add_argument("--init-device-id", nargs="?", const="", help="Create persistent identity, optionally using the supplied GC-XXXX ID")
    parser.add_argument("--init-pairing", action="store_true", help="Manufacturing only: create and print this device's pairing QR payload")
    parser.add_argument("--rotate-pairing", action="store_true", help="Destructive service operation: replace the pairing secret and print a new QR payload")
    parser.add_argument("--pairing-owner", default="golf", help="Service account that owns the mode-0600 pairing file")
    parser.add_argument("--hardware-revision", default="prototype-pizero-w")
    parser.add_argument("--force-setup", action="store_true", help="Development only: enter setup even when normal Wi-Fi is connected")
    parser.add_argument("--setup-duration-seconds", type=int, help="Development only: leave forced setup safely after this many seconds")
    parser.add_argument("--cleanup-only", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()
    manufacturing = args.init_device_id is not None or args.init_pairing or args.rotate_pairing
    if args.init_pairing and args.rotate_pairing:
        parser.error("--init-pairing and --rotate-pairing are mutually exclusive")
    if manufacturing and (args.force_setup or args.setup_duration_seconds is not None or args.cleanup_only):
        parser.error("manufacturing initialization cannot be combined with forced setup")
    if args.setup_duration_seconds is not None and not args.force_setup:
        parser.error("--setup-duration-seconds requires --force-setup")
    if args.setup_duration_seconds is not None and args.setup_duration_seconds <= 0:
        parser.error("--setup-duration-seconds must be a positive integer")
    logging.basicConfig(level=os.environ.get("GOLFCAM_PROVISION_LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)s %(message)s")
    install_termination_handlers()
    if args.init_device_id is not None:
        identity = create_identity(args.init_device_id or None, args.hardware_revision)
        save_identity(identity, args.identity_path, owner=args.pairing_owner or None)
        if not args.init_pairing:
            print(identity.deviceId)
            return
    if args.init_pairing or args.rotate_pairing:
        identity = load_identity(args.identity_path)
        credential = create_pairing_credential()
        save_pairing_credential(
            credential,
            args.pairing_path,
            overwrite=args.rotate_pairing,
            owner=args.pairing_owner or None,
        )
        print(pairing_uri(identity, credential))
        return
    runner = SubprocessRunner()
    access_point = SetupAccessPoint(
        runner, SubprocessLauncher(),
        runtime_directory=Path(os.environ.get("GOLFCAM_PROVISION_RUNTIME_DIRECTORY", DEFAULT_RUNTIME_DIRECTORY)),
        country_code=os.environ.get("GOLFCAM_WIFI_COUNTRY", "CH").upper(),
        channel=int(os.environ.get("GOLFCAM_SETUP_CHANNEL", "6")),
        startup_delay=float(os.environ.get("GOLFCAM_AP_STARTUP_DELAY_SECONDS", "1")),
        health_attempts=int(os.environ.get("GOLFCAM_AP_HEALTH_ATTEMPTS", "10")),
    )
    network = NetworkManager(
        runner,
        reacquire_timeout=int(os.environ.get("GOLFCAM_NM_REACQUIRE_TIMEOUT_SECONDS", "15")),
        reconnect_timeout=int(os.environ.get("GOLFCAM_NM_RECONNECT_TIMEOUT_SECONDS", "15")),
        recovery_attempts=int(os.environ.get("GOLFCAM_NM_RECOVERY_ATTEMPTS", "2")),
        max_recovery_profiles=int(os.environ.get("GOLFCAM_NM_MAX_RECOVERY_PROFILES", "5")),
    )
    if args.cleanup_only:
        cleanup_stale_service_state(access_point, network)
        return
    try:
        password = resolve_setup_password(args.pairing_path)
    except ProvisioningError as error:
        raise SystemExit(str(error)) from error
    identity = load_identity(args.identity_path)
    pending_action = load_pending_action(args.action_path)
    if pending_action is not None and pending_action["deviceId"] != identity.deviceId:
        raise SystemExit("Pending provisioning action is for a different device")
    if pending_action is not None and pending_action["action"] == "factory-reset":
        identity = update_identity_role(args.identity_path, None)
    controller = ProvisioningController(identity, network, access_point, password,
        connect_timeout=int(os.environ.get("GOLFCAM_CONNECT_TIMEOUT_SECONDS", "35")),
        transition_delay=float(os.environ.get("GOLFCAM_TRANSITION_DELAY_SECONDS", "2")))
    run_service(
        controller,
        int(os.environ.get("GOLFCAM_WIFI_GRACE_SECONDS", "45")),
        int(os.environ.get("GOLFCAM_NM_READY_TIMEOUT_SECONDS", "30")),
        force_setup=args.force_setup or pending_action is not None,
        setup_duration_seconds=args.setup_duration_seconds,
        action_path=args.action_path if pending_action is not None else None,
        factory_reset=(
            pending_action is not None and pending_action["action"] == "factory-reset"
        ),
    )


if __name__ == "__main__":
    main()
