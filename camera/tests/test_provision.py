import json
import logging
import subprocess
import sys
import threading
from pathlib import Path
from unittest.mock import patch

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
import provision


class FakeNetwork:
    def __init__(self, connected=False, connect_result=True):
        self.connected = connected
        self.connect_result = connect_result
        self.started = []
        self.stopped = 0
        self.saved = []
        self.waited = []

    def wait_ready(self, timeout): self.waited.append(timeout)
    def has_normal_wifi(self): return self.connected
    def start_setup_ap(self, ssid, password): self.started.append((ssid, password))
    def stop_setup_ap(self): self.stopped += 1
    def visible_networks(self): return [{"ssid": "Clubhouse", "signal": 80, "security": "WPA2", "inUse": False}]
    def create_or_update_wifi(self, ssid, password):
        self.saved.append((ssid, password))
        return "managed-profile"
    def connect(self, profile, timeout): return self.connect_result


@pytest.fixture
def identity():
    return provision.create_identity("GC-A7F2")


def test_identity_is_persistent_and_not_silently_replaced(tmp_path):
    path = tmp_path / "device.json"
    identity = provision.create_identity("GC-A7F2", "test-hardware")
    provision.save_identity(identity, path)
    assert provision.load_identity(path) == identity
    with pytest.raises(provision.ProvisioningError, match="Refusing to replace"):
        provision.save_identity(provision.create_identity("GC-B8E3"), path)
    assert json.loads(path.read_text())["deviceId"] == "GC-A7F2"


def test_connected_boot_remains_dormant(identity):
    network = FakeNetwork(connected=True)
    controller = provision.ProvisioningController(identity, network, "development-password", busy_probe=lambda: False)
    provision.run_service(controller, grace_period=0, nm_ready_timeout=7)
    assert controller.snapshot()["state"] == "dormant"
    assert network.started == []


def test_disconnected_boot_enters_setup(identity):
    network = FakeNetwork(connected=False)
    controller = provision.ProvisioningController(identity, network, "development-password", busy_probe=lambda: False)
    served = threading.Event()
    class FakeServer:
        def __init__(self, app): pass
        def serve(self): served.set()
    with patch.object(provision, "ApiServer", FakeServer):
        provision.run_service(controller, grace_period=0, nm_ready_timeout=7)
    assert served.is_set()
    assert controller.snapshot()["setupActive"] is True
    assert network.started == [("GolfCam-Setup-A7F2", "development-password")]


def test_network_transition_waits_for_active_recording(identity):
    network = FakeNetwork()
    busy = iter([True, True, False])
    sleeps = []
    controller = provision.ProvisioningController(
        identity, network, "development-password",
        busy_probe=lambda: next(busy), sleep=sleeps.append,
    )
    controller.enter_setup()
    assert sleeps == [2, 2]
    assert network.started == [("GolfCam-Setup-A7F2", "development-password")]


def test_visible_network_parsing_deduplicates_and_ignores_blank_ssids():
    output = "Cafe\\:Guest:71:WPA2:*\nCafe\\:Guest:42:WPA2:\n:99:WPA2:\nOpen:55::\n"
    assert provision.parse_visible_networks(output) == [
        {"ssid": "Cafe:Guest", "signal": 71, "security": "WPA2", "inUse": True},
        {"ssid": "Open", "signal": 55, "security": "Open", "inUse": False},
    ]


@pytest.mark.parametrize("body", [None, {}, {"ssid": ""}, {"ssid": "x" * 33}, {"ssid": "Home", "password": "short"}, {"ssid": "Home", "password": 123}])
def test_invalid_wifi_request(body):
    with pytest.raises(provision.ProvisioningError):
        provision.validate_wifi_request(body)


def test_valid_request_is_accepted_without_password_in_response_or_log(identity, caplog):
    network = FakeNetwork()
    controller = provision.ProvisioningController(identity, network, "development-password", transition_delay=60)
    controller.state = "setup"
    client = provision.create_app(controller).test_client()
    caplog.set_level(logging.DEBUG)
    with patch.object(threading.Thread, "start", lambda self: None):
        response = client.post("/provision/wifi", json={"ssid": "Home", "password": "super-secret-password"})
    assert response.status_code == 202
    assert response.json == {"accepted": True, "deviceId": "GC-A7F2", "ssid": "Home", "state": "credentials_received"}
    assert "super-secret-password" not in response.get_data(as_text=True)
    assert "super-secret-password" not in caplog.text


def test_failed_connection_returns_to_setup(identity):
    network = FakeNetwork(connect_result=False)
    controller = provision.ProvisioningController(identity, network, "development-password", transition_delay=0, busy_probe=lambda: False, sleep=lambda _: None)
    controller.state = "setup"
    controller.submit("Home", "incorrect-password")
    for thread in threading.enumerate():
        if thread is not threading.current_thread() and thread.name != "MainThread":
            thread.join(timeout=1)
    state = controller.snapshot()
    assert state["state"] == "connection_failed"
    assert state["setupActive"] is True
    assert network.stopped == 1
    assert len(network.started) == 1
    assert "password" in state["error"].lower()


class RecordingRunner:
    def __init__(self): self.commands = []
    def run(self, command, timeout=None, check=True):
        self.commands.append(command)
        exists = command[:6] == ["nmcli", "-t", "-f", "NAME", "connection", "show"]
        return subprocess.CompletedProcess(command, 1 if exists else 0, "", "")


def test_managed_profiles_do_not_delete_unrelated_connections():
    runner = RecordingRunner()
    manager = provision.NetworkManager(runner)
    manager.create_or_update_wifi("Home", "correct-password")
    flat = [item for command in runner.commands for item in command]
    assert "delete" not in flat
    assert "forget" not in flat
    assert "Home" in flat
    assert provision.DEFAULT_SETUP_PROFILE not in flat


def test_subprocess_log_redacts_psk(caplog):
    caplog.set_level(logging.DEBUG, logger="golfcam.provision")
    runner = provision.SubprocessRunner()
    with patch("subprocess.run", return_value=subprocess.CompletedProcess([], 0, "", "")):
        runner.run(["nmcli", "connection", "modify", "profile", "802-11-wireless-security.psk", "top-secret"])
    assert "top-secret" not in caplog.text
