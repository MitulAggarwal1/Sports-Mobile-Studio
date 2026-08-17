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
from device_identity import PairingCredential


class FakeNetwork:
    def __init__(self, connected=False, connect_result=True, networks=None, recovery_failure=None):
        self.connected = connected
        self.connect_result = connect_result
        self.networks = networks or [{"ssid": "Clubhouse", "signal": 80, "security": "WPA2", "inUse": False}]
        self.events = []
        self.saved = []
        self.recovery_failure = recovery_failure

    def wait_ready(self, timeout): self.events.append(("wait", timeout))
    def has_normal_wifi(self): self.events.append("has_normal"); return self.connected
    def visible_networks(self): self.events.append("scan"); return self.networks
    def relinquish(self): self.events.append("relinquish")
    def reclaim(self): self.events.append("reclaim")
    def prepare_managed_client(self, reset_ownership=False):
        self.events.append(("prepare", reset_ownership)); return None
    def recover_normal_wifi(self):
        self.events.append("recover")
        if self.recovery_failure: raise self.recovery_failure
        self.connected = True
        return "FibreBox"
    def create_or_update_wifi(self, ssid, password):
        self.events.append("save")
        self.saved.append((ssid, password))
        return "managed-profile"
    def delete_golfcam_profiles(self):
        self.events.append("delete-golfcam-profiles")
        return ["golfcam-wifi-test"]
    def connect(self, profile, timeout): self.events.append(("connect", profile, timeout)); return self.connect_result


class FakeAccessPoint:
    def __init__(self, failure=None): self.failure, self.events = failure, []
    def start(self, ssid, password):
        self.events.append(("start", ssid, password))
        if self.failure: raise self.failure
    def stop(self): self.events.append("stop")


class RecordingRunner:
    def __init__(self): self.commands = []
    def run(self, command, timeout=None, check=True):
        self.commands.append(command)
        profile_query = command[:6] == ["nmcli", "-t", "-f", "NAME", "connection", "show"]
        if command[0] == "hostapd_cli":
            return subprocess.CompletedProcess(command, 0, "PONG\n", "")
        return subprocess.CompletedProcess(command, 1 if profile_query else 0, "", "")


class RecoveryRunner:
    def __init__(self, states, profile_output=None):
        self.states = list(states)
        self.last_state = self.states[-1] if self.states else (30, None)
        self.profile_output = profile_output or (
            "FibreBox:uuid-high:802-11-wireless:yes:100\n"
            "iPhone:uuid-low:802-11-wireless:yes:20\n"
            "Disabled:uuid-off:802-11-wireless:no:500\n"
        )
        self.commands = []

    def run(self, command, timeout=None, check=True):
        self.commands.append(command)
        if command[:4] == ["nmcli", "-t", "-f", "GENERAL.STATE,GENERAL.CONNECTION"]:
            state, connection = self.states.pop(0) if self.states else self.last_state
            self.last_state = (state, connection)
            output = f"GENERAL.STATE:{state} ({'connected' if state == 100 else 'disconnected'})\n"
            output += f"GENERAL.CONNECTION:{connection or '--'}\n"
            return subprocess.CompletedProcess(command, 0, output, "")
        if any("AUTOCONNECT-PRIORITY" in value for value in command):
            return subprocess.CompletedProcess(command, 0, self.profile_output, "")
        return subprocess.CompletedProcess(command, 0, "", "")


class FakeProcess:
    def __init__(self, return_code=None):
        self.return_code, self.terminated, self.killed = return_code, False, False
    def poll(self): return self.return_code
    def terminate(self): self.terminated = True; self.return_code = 0
    def wait(self, timeout=None): return self.return_code or 0
    def kill(self): self.killed = True; self.return_code = -9


class FakeLauncher:
    def __init__(self, processes): self.processes, self.commands = list(processes), []
    def start(self, command):
        self.commands.append(command)
        return self.processes.pop(0)


@pytest.fixture
def identity(): return provision.create_identity("GC-A7F2")


def controller(identity, network=None, access_point=None, **kwargs):
    return provision.ProvisioningController(
        identity, network or FakeNetwork(), access_point or FakeAccessPoint(),
        "development-password", busy_probe=lambda: False, **kwargs,
    )


def test_identity_is_persistent_and_not_silently_replaced(tmp_path):
    path = tmp_path / "device.json"
    value = provision.create_identity("GC-A7F2", "test-hardware")
    provision.save_identity(value, path)
    assert provision.load_identity(path) == value
    with pytest.raises(provision.ProvisioningError, match="Refusing to replace"):
        provision.save_identity(provision.create_identity("GC-B8E3"), path)
    assert json.loads(path.read_text())["deviceId"] == "GC-A7F2"


def test_connected_boot_remains_dormant(identity):
    network = FakeNetwork(connected=True)
    current = controller(identity, network)
    provision.run_service(current, grace_period=0, nm_ready_timeout=7)
    assert current.snapshot()["state"] == "dormant"
    assert "relinquish" not in network.events
    assert network.events == [("wait", 7), "has_normal"]


def test_factory_reset_waits_for_networkmanager_then_deletes_owned_profiles(identity, tmp_path):
    network, ap = FakeNetwork(connected=True), FakeAccessPoint()
    current = controller(identity, network, ap)
    action_path = tmp_path / "action.json"
    action_path.write_text("pending", encoding="utf-8")
    class FakeServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True): pass
        def shutdown(self): pass
    with patch.object(provision, "ApiServer", FakeServer):
        provision.run_service(
            current, 45, 7,
            force_setup=True,
            action_path=action_path,
            factory_reset=True,
        )
    assert network.events[:2] == [("wait", 7), "delete-golfcam-profiles"]
    assert not action_path.exists()


def test_networkmanager_to_hostapd_handoff_and_cached_scan(identity):
    network, ap = FakeNetwork(), FakeAccessPoint()
    current = controller(identity, network, ap)
    current.enter_setup()
    assert network.events == ["scan", "relinquish"]
    assert ap.events == [("start", "GolfCam-Setup-A7F2", "development-password")]
    assert current.visible_networks()[0]["ssid"] == "Clubhouse"
    assert current.snapshot()["networkScanMode"] == "pre_ap_cache"
    assert current.snapshot()["manualSsidSupported"] is True


def test_hostapd_receives_derived_wifi_password_not_master_secret(identity, tmp_path):
    master = "abcdefghijklmnopqrstuvwxyzABCDEF"
    pairing_path = tmp_path / "pairing.json"
    provision.save_pairing_credential(
        PairingCredential(1, master), pairing_path, owner=None
    )
    password = provision.resolve_setup_password(pairing_path, {})
    network, ap = FakeNetwork(), FakeAccessPoint()
    current = controller(identity, network, ap)
    current.setup_password = password

    current.enter_setup()

    assert ap.events == [("start", "GolfCam-Setup-A7F2", password)]
    assert password == "C1CS5TZSk1NB8usq6j9SNgjxoqMKg7H0qJ4DLVOS_7M"
    assert master not in repr(ap.events)


def test_api_only_starts_after_successful_ap_setup(identity):
    network = FakeNetwork()
    current = controller(identity, network, FakeAccessPoint(provision.ProvisioningError("hostapd failed")))
    with patch.object(provision, "ApiServer") as server:
        with pytest.raises(provision.ProvisioningError, match="hostapd failed"):
            provision.run_service(current, grace_period=0, nm_ready_timeout=1)
    server.assert_not_called()
    assert network.events[-1] == "recover"


def test_durable_action_startup_failure_is_fail_closed_without_retry_loop(
    identity, tmp_path, caplog
):
    action_path = tmp_path / "provision-action.json"
    action_path.write_text('{"action":"enter-setup"}', encoding="utf-8")
    network = FakeNetwork(connected=True)
    ap = FakeAccessPoint(provision.ProvisioningError("dnsmasq status 3"))
    current = controller(identity, network, ap)
    caplog.set_level(logging.INFO)
    with patch.object(provision, "ApiServer") as server:
        provision.run_service(
            current,
            grace_period=45,
            nm_ready_timeout=10,
            force_setup=True,
            action_path=action_path,
        )

    server.assert_not_called()
    assert action_path.exists()
    assert network.events == [("wait", 10), "scan", "relinquish", "recover"]
    assert ap.events == [
        ("start", "GolfCam-Setup-A7F2", "development-password"),
        "stop",
    ]
    assert "automatic retry is suppressed" in caplog.text


def test_successful_setup_exposes_api_then_cleans_up_on_service_stop(identity):
    network, ap = FakeNetwork(), FakeAccessPoint()
    current = controller(identity, network, ap)
    served = []
    class FakeServer:
        def __init__(self, app): served.append("created")
        def serve(self, duration_seconds=None, timeout_guard=lambda: True): served.append(("served", duration_seconds))
        def shutdown(self): served.append("shutdown")
    with patch.object(provision, "ApiServer", FakeServer):
        provision.run_service(current, grace_period=0, nm_ready_timeout=1)
    assert served == ["created", ("served", None)]
    assert ap.events[-1] == "stop"
    assert network.events[-1] == "recover"


def test_api_server_construction_failure_cleans_ap_and_restores_networkmanager(
    identity, tmp_path
):
    network, ap = FakeNetwork(), FakeAccessPoint()
    current = controller(identity, network, ap)
    action_path = tmp_path / "provision-action.json"
    action_path.write_text("pending", encoding="utf-8")

    class BindFailureServer:
        def __init__(self, app):
            raise OSError("port 8090 already in use")

    with patch.object(provision, "ApiServer", BindFailureServer):
        with pytest.raises(OSError, match="8090"):
            provision.run_service(
                current, 0, 1, force_setup=True, action_path=action_path
            )

    assert ap.events[-1] == "stop"
    assert network.events[-1] == "recover"
    assert action_path.exists()


def test_exception_during_api_lifetime_cleans_children_and_network(identity):
    network, ap = FakeNetwork(), FakeAccessPoint()
    current = controller(identity, network, ap)

    class FailingServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True):
            raise RuntimeError("API server failed")
        def shutdown(self): pass

    with patch.object(provision, "ApiServer", FailingServer):
        with pytest.raises(RuntimeError, match="API server failed"):
            provision.run_service(current, 0, 1, force_setup=True)

    assert ap.events[-1] == "stop"
    assert network.events[-1] == "recover"


def test_sigterm_during_api_lifetime_runs_full_cleanup(identity):
    network, ap = FakeNetwork(), FakeAccessPoint()
    current = controller(identity, network, ap)
    handlers = {}

    with patch.object(
        provision.signal, "signal",
        side_effect=lambda signum, handler: handlers.__setitem__(signum, handler),
    ):
        provision.install_termination_handlers()

    class TerminatedServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True):
            handlers[provision.signal.SIGTERM](provision.signal.SIGTERM, None)
        def shutdown(self): pass

    with patch.object(provision, "ApiServer", TerminatedServer):
        with pytest.raises(SystemExit) as exit_info:
            provision.run_service(current, 0, 1, force_setup=True)

    assert exit_info.value.code == 0
    assert ap.events[-1] == "stop"
    assert network.events[-1] == "recover"


def test_shutdown_removes_ap_before_waiting_for_busy_camera(identity):
    network, ap = FakeNetwork(), FakeAccessPoint()
    busy_states = iter([True, False])
    observed = []
    current = provision.ProvisioningController(
        identity,
        network,
        ap,
        "development-password",
        busy_probe=lambda: next(busy_states),
        sleep=lambda _: observed.append(ap.events[-1]),
    )

    current.shutdown()

    assert observed == ["stop"]
    assert ap.events == ["stop"]
    assert network.events == ["recover"]


def test_successful_shutdown_removes_networkmanager_handoff_marker(identity, tmp_path):
    network = FakeNetwork()
    access_point = FakeAccessPoint()
    access_point.runtime_directory = tmp_path
    current = controller(identity, network, access_point)

    current.shutdown()

    assert not (tmp_path / "handoff.pending").exists()


def test_failed_networkmanager_handoff_retains_cleanup_marker(identity, tmp_path):
    failure = provision.ProvisioningError("normal Wi-Fi unavailable")
    network = FakeNetwork(recovery_failure=failure)
    access_point = FakeAccessPoint()
    access_point.runtime_directory = tmp_path
    current = controller(identity, network, access_point)

    with pytest.raises(provision.ProvisioningError, match="normal Wi-Fi unavailable"):
        current.shutdown()

    assert access_point.events == ["stop"]
    assert (tmp_path / "handoff.pending").exists()


def test_force_setup_bypasses_connected_wifi_and_preserves_profiles(identity):
    network, ap, served = FakeNetwork(connected=True), FakeAccessPoint(), []
    current = controller(identity, network, ap)
    class FakeServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True): served.append(duration_seconds)
        def shutdown(self): pass
    with patch.object(provision, "ApiServer", FakeServer):
        provision.run_service(
            current, grace_period=45, nm_ready_timeout=9,
            force_setup=True, setup_duration_seconds=60,
        )
    assert "has_normal" not in network.events
    assert network.events == [("wait", 9), "scan", "relinquish", "recover"]
    assert network.saved == []
    assert served == [60]
    assert ap.events[-1] == "stop"


def test_force_setup_startup_failure_restores_networkmanager(identity):
    network = FakeNetwork(connected=True)
    ap = FakeAccessPoint(provision.ProvisioningError("hostapd failed"))
    current = controller(identity, network, ap)
    with pytest.raises(provision.ProvisioningError, match="Setup AP startup failed"):
        provision.run_service(current, 45, 10, force_setup=True)
    assert ap.events[-1] == "stop"
    assert network.events == [("wait", 10), "scan", "relinquish", "recover"]
    assert network.saved == []


def test_force_setup_timeout_cleans_ap_address_and_resumes_saved_wifi(identity):
    network, ap, durations = FakeNetwork(connected=True), FakeAccessPoint(), []
    current = controller(identity, network, ap)
    class TimeoutServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True):
            assert timeout_guard() is True
            durations.append(duration_seconds)
        def shutdown(self): pass
    with patch.object(provision, "ApiServer", TimeoutServer):
        provision.run_service(current, 45, 10, force_setup=True, setup_duration_seconds=12)
    assert durations == [12]
    assert ap.events[-1] == "stop"
    assert network.events[-1] == "recover"


def test_timed_force_setup_recovery_failure_returns_nonzero(identity):
    failure = provision.ProvisioningError("normal Wi-Fi unavailable")
    network = FakeNetwork(connected=True, recovery_failure=failure)
    current = controller(identity, network, FakeAccessPoint())
    class TimeoutServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True): pass
        def shutdown(self): pass
    with patch.object(provision, "ApiServer", TimeoutServer):
        with pytest.raises(provision.ProvisioningError, match="normal Wi-Fi unavailable"):
            provision.run_service(current, 45, 10, force_setup=True, setup_duration_seconds=60)


def test_timeout_stops_ap_and_removes_address_before_networkmanager_recovery(identity):
    events = []
    class OrderedAccessPoint(FakeAccessPoint):
        def stop(self): events.extend(["hostapd-stop", "dnsmasq-stop", "address-removed"])
    class OrderedNetwork(FakeNetwork):
        def recover_normal_wifi(self): events.append("networkmanager-reacquire"); return "FibreBox"
    current = controller(identity, OrderedNetwork(connected=True), OrderedAccessPoint())
    class TimeoutServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True): pass
        def shutdown(self): pass
    with patch.object(provision, "ApiServer", TimeoutServer):
        provision.run_service(current, 45, 10, force_setup=True, setup_duration_seconds=60)
    # First stop is the idempotent cleanup at AP start; inspect final timeout teardown.
    assert events[-4:] == [
        "hostapd-stop", "dnsmasq-stop", "address-removed", "networkmanager-reacquire"
    ]


def test_api_server_duration_schedules_shutdown():
    events = []
    class FakeWsgiServer:
        def serve_forever(self): events.append("serve")
        def shutdown(self): events.append("shutdown")
    class ImmediateTimer:
        def __init__(self, seconds, callback):
            events.append(("timer", seconds)); self.callback = callback; self.daemon = False
        def start(self): self.callback()
        def cancel(self): events.append("cancel")
    server = provision.ApiServer.__new__(provision.ApiServer)
    server.server = FakeWsgiServer()
    with patch.object(threading, "Timer", ImmediateTimer):
        server.serve(60)
    assert events == [("timer", 60), "shutdown", "serve", "cancel"]


def test_api_server_duration_does_not_interrupt_submitted_credentials():
    events = []
    class FakeWsgiServer:
        def serve_forever(self): events.append("serve")
        def shutdown(self): events.append("shutdown")
    class ImmediateTimer:
        def __init__(self, seconds, callback): self.callback = callback; self.daemon = False
        def start(self): self.callback()
        def cancel(self): events.append("cancel")
    server = provision.ApiServer.__new__(provision.ApiServer)
    server.server = FakeWsgiServer()
    with patch.object(threading, "Timer", ImmediateTimer):
        server.serve(60, timeout_guard=lambda: False)
    assert events == ["serve", "cancel"]


def make_access_point(tmp_path, process_codes):
    runner = RecordingRunner()
    processes = [FakeProcess(code) for code in process_codes]
    launcher = FakeLauncher(processes)
    access_point = provision.SetupAccessPoint(
        runner, launcher, runtime_directory=tmp_path, startup_delay=0, sleep=lambda _: None,
    )
    return access_point, runner, launcher, processes


def test_successful_hostapd_dnsmasq_setup_and_ip_assignment(tmp_path):
    access_point, runner, launcher, _ = make_access_point(tmp_path, [None, None])
    access_point.start("GolfCam-Setup-A7F2", "development-password")
    assert access_point.active
    assert [command[0] for command in launcher.commands] == ["dnsmasq", "hostapd"]
    assert "development-password" not in repr(launcher.commands)
    assert ["ip", "address", "replace", "192.168.4.1/24", "dev", "wlan0"] in runner.commands
    hostapd = (tmp_path / "hostapd.conf").read_text()
    assert "driver=nl80211" in hostapd and "country_code=CH" in hostapd
    assert "hw_mode=g\nchannel=6" in hostapd and "ignore_broadcast_ssid=0" in hostapd
    assert "wpa=2" in hostapd
    dnsmasq = (tmp_path / "dnsmasq.conf").read_text()
    assert (
        f"dhcp-leasefile={(tmp_path / 'dnsmasq.leases').as_posix()}" in dnsmasq
    )
    assert "/var/lib/misc/dnsmasq.leases" not in dnsmasq
    assert "dhcp-range=192.168.4.10,192.168.4.50,255.255.255.0,12h" in dnsmasq
    assert "address=/#/192.168.4.1" in dnsmasq


def test_dnsmasq_startup_failure_cleans_address_and_skips_hostapd(tmp_path):
    access_point, runner, launcher, _ = make_access_point(tmp_path, [3])
    with pytest.raises(provision.ProvisioningError, match="dnsmasq.*status 3"):
        access_point.start("GolfCam-Setup-A7F2", "development-password")
    assert len(launcher.commands) == 1
    assert ["ip", "address", "del", "192.168.4.1/24", "dev", "wlan0"] in runner.commands


def test_hostapd_startup_failure_stops_dnsmasq_and_cleans_address(tmp_path):
    access_point, runner, _, processes = make_access_point(tmp_path, [None, 4])
    with pytest.raises(provision.ProvisioningError, match="hostapd.*status 4"):
        access_point.start("GolfCam-Setup-A7F2", "development-password")
    assert processes[0].terminated is True
    assert ["ip", "address", "del", "192.168.4.1/24", "dev", "wlan0"] in runner.commands


def test_hostapd_readiness_timeout_is_detected(tmp_path):
    access_point, runner, _, processes = make_access_point(tmp_path, [None, None])
    original_run = runner.run
    def no_pong(command, timeout=None, check=True):
        if command[0] == "hostapd_cli":
            runner.commands.append(command)
            return subprocess.CompletedProcess(command, 1, "FAIL\n", "")
        return original_run(command, timeout, check)
    runner.run = no_pong
    access_point.health_attempts = 2
    with pytest.raises(provision.ProvisioningError, match="did not report AP readiness"):
        access_point.start("GolfCam-Setup-A7F2", "development-password")
    assert processes[0].terminated and processes[1].terminated


def test_repeated_setup_start_is_idempotent(tmp_path):
    access_point, runner, launcher, _ = make_access_point(tmp_path, [None, None])
    access_point.start("GolfCam-Setup-A7F2", "development-password")
    command_count = len(runner.commands)
    access_point.start("GolfCam-Setup-A7F2", "development-password")
    assert len(launcher.commands) == 2 and len(runner.commands) == command_count


def test_access_point_stop_terminates_children_removes_address_and_runtime_files(tmp_path):
    access_point, runner, _, processes = make_access_point(tmp_path, [None, None])
    access_point.start("GolfCam-Setup-A7F2", "development-password")
    lease_path = tmp_path / "dnsmasq.leases"
    lease_path.write_text("test lease", encoding="utf-8")
    access_point.stop()
    assert processes[0].terminated and processes[1].terminated
    assert ["ip", "address", "del", "192.168.4.1/24", "dev", "wlan0"] in runner.commands
    assert not (tmp_path / "hostapd.conf").exists()
    assert not (tmp_path / "dnsmasq.conf").exists()
    assert not lease_path.exists()


def test_subprocess_children_use_private_groups_and_parent_death_signal():
    process = FakeProcess()
    with patch.object(provision.os, "getpid", return_value=4242), patch.object(
        provision.subprocess, "Popen", return_value=process
    ) as popen:
        returned = provision.SubprocessLauncher().start(["hostapd", "test.conf"])

    assert returned is process
    arguments, kwargs = popen.call_args
    wrapped = arguments[0]
    assert wrapped[:2] == [provision.sys.executable, "-c"]
    assert wrapped[2] == provision._PARENT_DEATH_WRAPPER
    assert wrapped[3:] == ["4242", "hostapd", "test.conf"]
    assert kwargs["start_new_session"] is True
    assert "preexec_fn" not in kwargs


def test_parent_death_wrapper_arms_signal_and_closes_parent_exit_race():
    wrapper = provision._PARENT_DEATH_WRAPPER
    compile(wrapper, "<parent-death-wrapper>", "exec")
    assert "prctl(1,signal.SIGTERM" in wrapper
    assert "os.getppid() == parent" in wrapper
    assert "os.kill(os.getpid(),signal.SIGTERM)" in wrapper
    assert "os.execvp" in wrapper


def test_access_point_stops_the_owned_child_process_group():
    process = FakeProcess()
    process.pid = 6262
    with patch.object(
        provision.os, "getpgid", return_value=6262, create=True
    ), patch.object(
        provision.os, "killpg", create=True
    ) as kill_group:
        provision.SetupAccessPoint._stop_process(process, "hostapd")

    kill_group.assert_called_once_with(6262, provision.signal.SIGTERM)


def test_post_stop_cleanup_removes_runtime_and_restores_networkmanager(tmp_path):
    access_point, runner, _, processes = make_access_point(tmp_path, [None, None])
    access_point.start("GolfCam-Setup-A7F2", "development-password")
    (tmp_path / "dnsmasq.leases").write_text("lease", encoding="utf-8")
    network = FakeNetwork()

    assert provision.cleanup_stale_service_state(access_point, network) is True

    assert processes[0].terminated and processes[1].terminated
    assert not (tmp_path / "hostapd.conf").exists()
    assert not (tmp_path / "dnsmasq.conf").exists()
    assert not (tmp_path / "dnsmasq.leases").exists()
    assert ["ip", "address", "del", "192.168.4.1/24", "dev", "wlan0"] in runner.commands
    assert network.events == ["recover"]


def test_post_stop_cleanup_is_noop_without_stale_ap_state(tmp_path):
    access_point, _, _, _ = make_access_point(tmp_path, [])
    network = FakeNetwork(connected=True)

    assert provision.cleanup_stale_service_state(access_point, network) is False
    assert network.events == []


def test_private_lease_path_matches_hardened_systemd_runtime(tmp_path):
    unit = (
        Path(__file__).resolve().parents[1]
        / "systemd"
        / "golfcam-provision.service"
    ).read_text(encoding="utf-8")
    path_unit = (
        Path(__file__).resolve().parents[1]
        / "systemd"
        / "golfcam-provision.path"
    ).read_text(encoding="utf-8")
    access_point, _, _, _ = make_access_point(
        tmp_path / "run" / "golfcam-provision", [None, None]
    )
    access_point.start("GolfCam-Setup-A7F2", "development-password")
    dnsmasq = (access_point.runtime_directory / "dnsmasq.conf").read_text()

    assert "RuntimeDirectory=golfcam-provision" in unit
    assert "RuntimeDirectoryMode=0700" in unit
    assert "ExecStopPost=/usr/bin/python3 /opt/golfcam/provision.py --cleanup-only" in unit
    assert "TimeoutStopSec=300" in unit
    assert "ProtectSystem=strict" in unit
    assert "ReadWritePaths=/var/lib/misc" not in unit
    assert "dhcp-leasefile=/run/golfcam-provision/dnsmasq.leases" in (
        provision.SetupAccessPoint(
            RecordingRunner(), FakeLauncher([])
        )._dnsmasq_config()
    )
    assert (access_point.runtime_directory / "dnsmasq.leases").as_posix() in dnsmasq
    assert "PathChanged=/var/lib/golfcam/provision-action.json" in path_unit
    assert "PathExists=" not in path_unit


def test_setup_to_networkmanager_handoff_and_success(identity):
    network, ap = FakeNetwork(connect_result=True), FakeAccessPoint()
    current = controller(identity, network, ap, transition_delay=0, sleep=lambda _: None)
    current.state = "setup"
    current._connect_after_response("Home", "correct-password")
    assert ap.events == ["stop"]
    assert network.events == [("prepare", False), "save", ("connect", "managed-profile", 35)]
    assert current.snapshot()["state"] == "connected"


def test_failed_customer_connection_restores_hostapd_setup(identity):
    network, ap = FakeNetwork(connect_result=False), FakeAccessPoint()
    current = controller(identity, network, ap, transition_delay=0, sleep=lambda _: None)
    current.state = "setup"
    current._connect_after_response("Home", "incorrect-password")
    assert ap.events == ["stop", ("start", "GolfCam-Setup-A7F2", "development-password")]
    assert network.events == [("prepare", False), "save", ("connect", "managed-profile", 35), "scan", "relinquish"]
    assert current.snapshot()["state"] == "connection_failed"


def test_failed_setup_restoration_requests_service_restart(identity):
    network = FakeNetwork(connect_result=False)
    ap = FakeAccessPoint(provision.ProvisioningError("radio failed"))
    ap.failure = None
    current = controller(identity, network, ap, transition_delay=0, sleep=lambda _: None)
    current.state = "setup"
    ap.failure = provision.ProvisioningError("radio failed")
    fatal = []
    current.fatal_callback = lambda: fatal.append(True)
    current._connect_after_response("Home", "incorrect-password")
    assert current.snapshot()["state"] == "setup_failed"
    assert current.fatal_failure is True
    assert fatal == [True]


def test_network_transition_waits_for_active_recording(identity):
    network, ap = FakeNetwork(), FakeAccessPoint()
    busy, sleeps = iter([True, True, False]), []
    current = provision.ProvisioningController(
        identity, network, ap, "development-password",
        busy_probe=lambda: next(busy), sleep=sleeps.append,
    )
    current.enter_setup()
    assert sleeps == [2, 2]
    assert network.events[:2] == ["scan", "relinquish"]


def test_force_setup_still_waits_for_recording_busy_protection(identity):
    network, ap, sleeps = FakeNetwork(connected=True), FakeAccessPoint(), []
    busy = iter([True, False, False])
    current = provision.ProvisioningController(
        identity, network, ap, "development-password",
        busy_probe=lambda: next(busy), sleep=sleeps.append,
    )
    class FakeServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True): pass
        def shutdown(self): pass
    with patch.object(provision, "ApiServer", FakeServer):
        provision.run_service(current, 45, 10, force_setup=True, setup_duration_seconds=1)
    assert sleeps == [2]
    assert network.events.index("relinquish") > network.events.index("scan")


def test_networkmanager_handoff_is_reversible_and_profiles_untouched():
    runner = RecordingRunner()
    manager = provision.NetworkManager(runner)
    manager.relinquish(); manager.reclaim()
    manager.create_or_update_wifi("Home", "correct-password")
    assert ["nmcli", "device", "disconnect", "wlan0"] in runner.commands
    assert ["nmcli", "device", "set", "wlan0", "managed", "no"] in runner.commands
    assert ["nmcli", "device", "set", "wlan0", "managed", "yes"] in runner.commands
    flat = [item for command in runner.commands for item in command]
    assert "delete" not in flat and "forget" not in flat


def test_networkmanager_reacquisition_delay_then_highest_priority_profile_succeeds(caplog):
    runner = RecoveryRunner([
        (10, None), (20, None), (30, None), (100, "FibreBox")
    ])
    sleeps = []
    manager = provision.NetworkManager(
        runner, reacquire_timeout=5, reconnect_timeout=4,
        recovery_attempts=2, sleep=sleeps.append,
    )
    caplog.set_level(logging.INFO)
    assert manager.recover_normal_wifi() == "FibreBox"
    assert sleeps[:3] == [1, 1, 1]
    activation = next(command for command in runner.commands if "uuid" in command)
    assert activation[activation.index("uuid") + 1] == "uuid-high"
    assert "Normal Wi-Fi restored: FibreBox" in caplog.text


def test_first_reconnect_attempt_fails_but_second_interface_recovery_succeeds():
    runner = RecoveryRunner([
        (30, None), (30, None), (30, None),
        (30, None), (100, "FibreBox"),
    ], profile_output="FibreBox:uuid-high:802-11-wireless:yes:100\n")
    manager = provision.NetworkManager(
        runner, reacquire_timeout=1, reconnect_timeout=1,
        recovery_attempts=2, sleep=lambda _: None,
    )
    assert manager.recover_normal_wifi() == "FibreBox"
    managed_no = [
        command for command in runner.commands
        if command == ["nmcli", "device", "set", "wlan0", "managed", "no"]
    ]
    assert len(managed_no) == 1
    activations = [command for command in runner.commands if "uuid" in command]
    assert len(activations) == 2


def test_final_reconnect_failure_is_bounded_and_raises_useful_error():
    runner = RecoveryRunner(
        [(30, None)] * 6,
        profile_output="FibreBox:uuid-high:802-11-wireless:yes:100\n",
    )
    manager = provision.NetworkManager(
        runner, reacquire_timeout=1, reconnect_timeout=1,
        recovery_attempts=2, sleep=lambda _: None,
    )
    with pytest.raises(provision.ProvisioningError, match="failed after 2 attempts"):
        manager.recover_normal_wifi()
    activations = [command for command in runner.commands if "uuid" in command]
    assert len(activations) == 2


def test_client_cleanup_precedes_networkmanager_and_never_edits_saved_profiles():
    runner = RecoveryRunner([(30, None), (100, "FibreBox")])
    manager = provision.NetworkManager(
        runner, reacquire_timeout=1, reconnect_timeout=1,
        recovery_attempts=1, sleep=lambda _: None,
    )
    assert manager.recover_normal_wifi() == "FibreBox"
    address_flush = runner.commands.index(["ip", "address", "flush", "dev", "wlan0"])
    link_down = runner.commands.index(["ip", "link", "set", "wlan0", "down"])
    managed_yes = runner.commands.index(["nmcli", "device", "set", "wlan0", "managed", "yes"])
    assert address_flush < link_down < managed_yes
    flattened = [value for command in runner.commands for value in command]
    assert "modify" not in flattened
    assert "delete" not in flattened


def test_cached_network_api_does_not_scan_while_ap_is_active(identity):
    networks = [{"ssid": "Before AP", "signal": 60, "security": "WPA2", "inUse": False}]
    network = FakeNetwork(networks=networks)
    current = controller(identity, network)
    current.enter_setup()
    network.visible_networks = lambda: (_ for _ in ()).throw(AssertionError("live scan attempted"))
    response = provision.create_app(current).test_client().get("/provision/networks")
    assert response.status_code == 200
    assert response.json["scanMode"] == "pre_ap_cache"
    assert response.json["manualSsidSupported"] is True
    assert response.json["networks"][0]["ssid"] == "Before AP"


def test_visible_network_parsing_deduplicates_and_ignores_blank_ssids():
    output = "Cafe\\:Guest:71:WPA2:*\nCafe\\:Guest:42:WPA2:\n:99:WPA2:\nOpen:55::\n"
    assert provision.parse_visible_networks(output) == [
        {"ssid": "Cafe:Guest", "signal": 71, "security": "WPA2", "inUse": True},
        {"ssid": "Open", "signal": 55, "security": "Open", "inUse": False},
    ]


@pytest.mark.parametrize("body", [None, {}, {"ssid": ""}, {"ssid": "x" * 33}, {"ssid": "Home", "password": "short"}, {"ssid": "Home", "password": 123}])
def test_invalid_wifi_request(body):
    with pytest.raises(provision.ProvisioningError): provision.validate_wifi_request(body)


def test_valid_request_returns_before_handoff_without_password_in_response_or_log(identity, caplog):
    network = FakeNetwork()
    current = controller(identity, network, transition_delay=60)
    current.state = "setup"
    caplog.set_level(logging.DEBUG)
    with patch.object(threading.Thread, "start", lambda self: None):
        response = provision.create_app(current).test_client().post(
            "/provision/wifi", json={"ssid": "Home", "password": "super-secret-password"},
        )
    assert response.status_code == 202
    assert response.json == {"accepted": True, "deviceId": "GC-A7F2", "ssid": "Home", "state": "credentials_received"}
    assert "super-secret-password" not in response.get_data(as_text=True)
    assert "super-secret-password" not in caplog.text
    assert network.saved == []


def test_subprocess_log_redacts_psk(caplog):
    caplog.set_level(logging.DEBUG, logger="golfcam.provision")
    with patch("subprocess.run", return_value=subprocess.CompletedProcess([], 0, "", "")):
        provision.SubprocessRunner().run([
            "nmcli", "connection", "modify", "profile",
            "802-11-wireless-security.psk", "top-secret",
        ])
    assert "top-secret" not in caplog.text


def test_force_setup_logs_no_setup_or_customer_password(identity, caplog):
    network, ap = FakeNetwork(connected=True), FakeAccessPoint()
    current = controller(identity, network, ap)
    class FakeServer:
        def __init__(self, app): pass
        def serve(self, duration_seconds=None, timeout_guard=lambda: True): pass
        def shutdown(self): pass
    caplog.set_level(logging.DEBUG)
    with patch.object(provision, "ApiServer", FakeServer):
        provision.run_service(current, 45, 10, force_setup=True, setup_duration_seconds=1)
    assert "development-password" not in caplog.text
    assert "customer-password" not in caplog.text
