import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock


CAMERA_DIRECTORY = Path(__file__).resolve().parents[1]
DEFAULT_CONFIG = CAMERA_DIRECTORY / "config" / "default.json"
sys.path.insert(0, str(CAMERA_DIRECTORY / "src"))
os.environ["GOLFCAM_CONFIG"] = str(DEFAULT_CONFIG)

import app as app_module  # noqa: E402
import device_identity as identity_module  # noqa: E402
from app import (  # noqa: E402
    ConfigurationError,
    build_rpicam_vid_command,
    load_camera_config,
)


VALID_CONFIG = {
    "recording": {
        "width": 1280,
        "height": 720,
        "fps": 30,
        "bitrate": 12000000,
        "sensorMode": "2304:1296:10",
        "shutterUs": None,
        "denoise": "cdn_off",
        "autofocusMode": "auto",
        "minimumValidFileSize": 100000,
    }
}


class CameraConfigTests(unittest.TestCase):
    def setUp(self):
        self.runtime_directory = tempfile.TemporaryDirectory()
        self.runtime_config_path = (
            Path(self.runtime_directory.name) / "config.json"
        )
        self.runtime_config_path.write_text(
            json.dumps(VALID_CONFIG),
            encoding="utf-8",
        )
        self.runtime_identity_path = (
            Path(self.runtime_directory.name) / "device.json"
        )
        identity_module.save_identity(
            identity_module.create_identity("GC-A001", "test-hardware"),
            self.runtime_identity_path,
        )

        self.original_config_path = app_module.CONFIG_PATH
        self.original_identity_path = app_module.IDENTITY_PATH
        self.original_device_identity = app_module.DEVICE_IDENTITY
        app_module.IDENTITY_PATH = self.runtime_identity_path
        app_module.DEVICE_IDENTITY = identity_module.load_identity(
            self.runtime_identity_path
        )
        with app_module.config_lock:
            self.original_camera_config = app_module.CAMERA_CONFIG
            app_module.CONFIG_PATH = self.runtime_config_path
            app_module.CAMERA_CONFIG = load_camera_config(
                self.runtime_config_path
            )

        with app_module.state_lock:
            self.original_camera_state = dict(app_module.camera_state)
            app_module.camera_state.update(
                {
                    "state": "ready",
                    "error": None,
                    "recordingStartedAt": None,
                    "recordingFinishedAt": None,
                }
            )
        app_module.recording_stop_requested.clear()
        with app_module.recording_process_lock:
            app_module.recording_process = None

        self.client = app_module.app.test_client()

    def tearDown(self):
        with app_module.state_lock:
            app_module.camera_state.clear()
            app_module.camera_state.update(self.original_camera_state)

        with app_module.config_lock:
            app_module.CONFIG_PATH = self.original_config_path
            app_module.CAMERA_CONFIG = self.original_camera_config
        with app_module.identity_lock:
            app_module.IDENTITY_PATH = self.original_identity_path
            app_module.DEVICE_IDENTITY = self.original_device_identity

        self.runtime_directory.cleanup()

    def write_config(self, config):
        temporary_directory = tempfile.TemporaryDirectory()
        self.addCleanup(temporary_directory.cleanup)
        config_path = Path(temporary_directory.name) / "config.json"
        config_path.write_text(json.dumps(config), encoding="utf-8")
        return config_path

    def test_valid_config_loads(self):
        config = load_camera_config(self.write_config(VALID_CONFIG))

        self.assertEqual(config.recording.width, 1280)
        self.assertEqual(config.to_dict(), VALID_CONFIG)

    def test_null_shutter_is_accepted(self):
        config = load_camera_config(self.write_config(VALID_CONFIG))

        self.assertIsNone(config.recording.shutterUs)

    def test_positive_shutter_is_accepted(self):
        raw_config = json.loads(json.dumps(VALID_CONFIG))
        raw_config["recording"]["shutterUs"] = 1000

        config = load_camera_config(self.write_config(raw_config))

        self.assertEqual(config.recording.shutterUs, 1000)

    def test_negative_shutter_is_rejected(self):
        raw_config = json.loads(json.dumps(VALID_CONFIG))
        raw_config["recording"]["shutterUs"] = -1

        with self.assertRaisesRegex(ConfigurationError, "shutterUs"):
            load_camera_config(self.write_config(raw_config))

    def test_missing_required_field_is_rejected(self):
        raw_config = json.loads(json.dumps(VALID_CONFIG))
        del raw_config["recording"]["bitrate"]

        with self.assertRaisesRegex(ConfigurationError, "recording.bitrate"):
            load_camera_config(self.write_config(raw_config))

    def test_malformed_json_is_rejected(self):
        temporary_directory = tempfile.TemporaryDirectory()
        self.addCleanup(temporary_directory.cleanup)
        config_path = Path(temporary_directory.name) / "config.json"
        config_path.write_text('{"recording":', encoding="utf-8")

        with self.assertRaisesRegex(ConfigurationError, "invalid JSON"):
            load_camera_config(config_path)

    def test_invalid_fps_is_rejected(self):
        raw_config = json.loads(json.dumps(VALID_CONFIG))
        raw_config["recording"]["fps"] = 0

        with self.assertRaisesRegex(ConfigurationError, "recording.fps"):
            load_camera_config(self.write_config(raw_config))

    def test_command_omits_shutter_when_null(self):
        config = load_camera_config(self.write_config(VALID_CONFIG))

        command = build_rpicam_vid_command(10_000, config)

        self.assertNotIn("--shutter", command)

    def test_command_includes_configured_shutter(self):
        raw_config = json.loads(json.dumps(VALID_CONFIG))
        raw_config["recording"]["shutterUs"] = 1500
        config = load_camera_config(self.write_config(raw_config))

        command = build_rpicam_vid_command(10_000, config)

        shutter_index = command.index("--shutter")
        self.assertEqual(command[shutter_index + 1], "1500")

    def test_command_uses_configured_recording_values(self):
        config = load_camera_config(self.write_config(VALID_CONFIG))

        command = build_rpicam_vid_command(12_345, config)

        expected_options = {
            "-t": "12345",
            "--mode": "2304:1296:10",
            "--width": "1280",
            "--height": "720",
            "--framerate": "30",
            "--bitrate": "12000000",
            "--denoise": "cdn_off",
            "--autofocus-mode": "auto",
        }
        for option, expected_value in expected_options.items():
            with self.subTest(option=option):
                option_index = command.index(option)
                self.assertEqual(command[option_index + 1], expected_value)

    def test_manual_recording_command_has_no_ten_second_limit(self):
        command = build_rpicam_vid_command(None)

        self.assertEqual(command[command.index("-t") + 1], "0")

    def test_manual_start_transitions_to_recording_and_duplicate_is_409(self):
        with mock.patch.object(app_module.threading, "Thread") as thread:
            first = self.client.post("/record/start")
            duplicate = self.client.post("/record/start")

        self.assertEqual(first.status_code, 202)
        self.assertEqual(first.get_json()["mode"], "manual")
        self.assertEqual(duplicate.status_code, 409)
        self.assertEqual(self.client.get("/status").get_json()["state"], "recording")
        thread.return_value.start.assert_called_once_with()

    def test_stop_while_recording_requests_process_shutdown(self):
        with app_module.state_lock:
            app_module.camera_state["state"] = "recording"

        response = self.client.post("/record/stop")

        self.assertEqual(response.status_code, 202)
        self.assertTrue(response.get_json()["accepted"])
        self.assertTrue(app_module.recording_stop_requested.is_set())

    def test_stop_while_idle_is_harmless(self):
        response = self.client.post("/record/stop")

        self.assertEqual(response.status_code, 200)
        self.assertFalse(response.get_json()["accepted"])
        self.assertEqual(response.get_json()["state"], "ready")

    def test_legacy_record_requires_explicit_duration(self):
        response = self.client.post("/record", json={})

        self.assertEqual(response.status_code, 400)
        self.assertIn("durationMs is required", response.get_json()["message"])

    def test_status_preserves_start_and_finish_timestamps(self):
        with mock.patch.object(app_module.time, "time", side_effect=[1004.3468504, 1021.5]):
            app_module.set_state("recording")
            recording = self.client.get("/status").get_json()
            app_module.set_state("ready")
            ready = self.client.get("/status").get_json()

        self.assertTrue(recording["busy"])
        self.assertEqual(recording["recordingStartedAt"], 1004.3468504)
        self.assertFalse(ready["busy"])
        self.assertEqual(ready["recordingFinishedAt"], 1021.5)

    def test_config_endpoint_returns_effective_config(self):
        response = self.client.get("/config")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.get_json(), VALID_CONFIG)

    def test_device_endpoint_returns_canonical_non_secret_identity(self):
        response = self.client.get("/device")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(
            response.get_json(),
            {
                "deviceId": "GC-A001",
                "hardwareRevision": "test-hardware",
                "role": None,
                "setupSsid": "GolfCam-Setup-A001",
            },
        )

    def test_role_assignment_is_atomic_and_preserves_identity_fields(self):
        replace_calls = []
        original_replace = identity_module.os.replace

        def track_replace(source, destination):
            replace_calls.append((Path(source), Path(destination)))
            original_replace(source, destination)

        with mock.patch.object(
            identity_module.os,
            "replace",
            side_effect=track_replace,
        ):
            response = self.client.put("/device/role", json={"role": "face"})

        persisted = identity_module.load_identity(self.runtime_identity_path)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(persisted.deviceId, "GC-A001")
        self.assertEqual(persisted.hardwareRevision, "test-hardware")
        self.assertEqual(persisted.setupSsid, "GolfCam-Setup-A001")
        self.assertEqual(persisted.role, "face")
        self.assertEqual(app_module.DEVICE_IDENTITY, persisted)
        self.assertEqual(len(replace_calls), 1)
        self.assertNotEqual(replace_calls[0][0], replace_calls[0][1])
        if os.name != "nt":
            self.assertEqual(
                self.runtime_identity_path.stat().st_mode & 0o777,
                0o600,
            )

    def test_invalid_role_is_rejected_without_changing_identity(self):
        before = self.runtime_identity_path.read_bytes()

        response = self.client.put("/device/role", json={"role": "rear"})

        self.assertEqual(response.status_code, 400)
        self.assertEqual(self.runtime_identity_path.read_bytes(), before)

    def test_role_change_is_rejected_while_recording_or_processing(self):
        for state in ("recording", "processing"):
            with self.subTest(state=state):
                with app_module.state_lock:
                    app_module.camera_state["state"] = state
                response = self.client.put("/device/role", json={"role": "dtl"})
                self.assertEqual(response.status_code, 409)
                self.assertIsNone(
                    identity_module.load_identity(self.runtime_identity_path).role
                )

    def test_status_uses_persistent_device_id_and_updated_role(self):
        self.client.put("/device/role", json={"role": "dtl"})

        health = self.client.get("/health").get_json()
        status = self.client.get("/status").get_json()

        self.assertEqual(health["role"], "dtl")
        self.assertEqual(status["deviceId"], "GC-A001")
        self.assertEqual(status["role"], "dtl")

    def test_successful_put_persists_config(self):
        requested_config = self.updated_config(width=1920)

        response = self.client.put("/config", json=requested_config)

        self.assertEqual(response.status_code, 200)
        self.assertEqual(
            load_camera_config(self.runtime_config_path).to_dict(),
            requested_config,
        )

    def test_successful_put_updates_get_config(self):
        requested_config = self.updated_config(fps=60)

        put_response = self.client.put("/config", json=requested_config)
        get_response = self.client.get("/config")

        self.assertEqual(put_response.status_code, 200)
        self.assertEqual(
            put_response.get_json(),
            {"updated": True, "config": requested_config},
        )
        self.assertEqual(get_response.get_json(), requested_config)

    def test_invalid_put_returns_400(self):
        requested_config = self.updated_config(fps=0)

        response = self.client.put("/config", json=requested_config)

        self.assertEqual(response.status_code, 400)
        self.assertFalse(response.get_json()["updated"])
        self.assertIn("recording.fps", response.get_json()["message"])

    def test_invalid_put_does_not_modify_persisted_config(self):
        original_contents = self.runtime_config_path.read_bytes()

        response = self.client.put(
            "/config",
            json=self.updated_config(fps=-1),
        )

        self.assertEqual(response.status_code, 400)
        self.assertEqual(
            self.runtime_config_path.read_bytes(),
            original_contents,
        )

    def test_invalid_put_does_not_modify_in_memory_config(self):
        response = self.client.put(
            "/config",
            json=self.updated_config(width=0),
        )

        self.assertEqual(response.status_code, 400)
        self.assertEqual(self.client.get("/config").get_json(), VALID_CONFIG)

    def test_put_while_recording_returns_409(self):
        self.assert_busy_update_rejected("recording")

    def test_put_while_processing_returns_409(self):
        self.assert_busy_update_rejected("processing")

    def test_put_supports_null_shutter(self):
        requested_config = self.updated_config(shutterUs=None)

        response = self.client.put("/config", json=requested_config)

        self.assertEqual(response.status_code, 200)
        self.assertIsNone(
            response.get_json()["config"]["recording"]["shutterUs"]
        )

    def test_positive_shutter_persists(self):
        requested_config = self.updated_config(shutterUs=2500)

        response = self.client.put("/config", json=requested_config)

        persisted_config = load_camera_config(self.runtime_config_path)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(persisted_config.recording.shutterUs, 2500)

    def test_put_uses_atomic_replacement_in_config_directory(self):
        original_replace = os.replace
        replace_calls = []

        def track_replace(source, destination):
            replace_calls.append((Path(source), Path(destination)))
            original_replace(source, destination)

        with mock.patch.object(
            app_module.os,
            "replace",
            side_effect=track_replace,
        ):
            response = self.client.put(
                "/config",
                json=self.updated_config(bitrate=8_000_000),
            )

        self.assertEqual(response.status_code, 200)
        self.assertEqual(len(replace_calls), 1)
        temporary_path, destination_path = replace_calls[0]
        self.assertNotEqual(temporary_path, destination_path)
        self.assertEqual(
            temporary_path.parent,
            self.runtime_config_path.parent,
        )
        self.assertEqual(destination_path, self.runtime_config_path)

    def test_recording_command_uses_new_config_after_put(self):
        response = self.client.put(
            "/config",
            json=self.updated_config(width=1920, shutterUs=3000),
        )

        command = build_rpicam_vid_command(10_000)

        self.assertEqual(response.status_code, 200)
        self.assertEqual(command[command.index("--width") + 1], "1920")
        self.assertEqual(command[command.index("--shutter") + 1], "3000")

    def test_existing_config_snapshot_is_not_mutated_by_later_put(self):
        with app_module.config_lock:
            recording_snapshot = app_module.CAMERA_CONFIG
        existing_command = build_rpicam_vid_command(
            10_000,
            recording_snapshot,
        )

        response = self.client.put(
            "/config",
            json=self.updated_config(width=1920),
        )

        next_command = build_rpicam_vid_command(10_000)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(
            existing_command[existing_command.index("--width") + 1],
            "1280",
        )
        self.assertEqual(recording_snapshot.recording.width, 1280)
        self.assertEqual(
            next_command[next_command.index("--width") + 1],
            "1920",
        )

    def test_failed_persistence_does_not_update_in_memory_config(self):
        with mock.patch.object(
            app_module.os,
            "replace",
            side_effect=OSError("replacement failed"),
        ):
            response = self.client.put(
                "/config",
                json=self.updated_config(width=1920),
            )

        self.assertEqual(response.status_code, 500)
        self.assertEqual(self.client.get("/config").get_json(), VALID_CONFIG)

    def updated_config(self, **recording_updates):
        config = json.loads(json.dumps(VALID_CONFIG))
        config["recording"].update(recording_updates)
        return config

    def assert_busy_update_rejected(self, state):
        original_contents = self.runtime_config_path.read_bytes()
        with app_module.state_lock:
            app_module.camera_state["state"] = state

        response = self.client.put(
            "/config",
            json=self.updated_config(width=1920),
        )

        self.assertEqual(response.status_code, 409)
        self.assertEqual(response.get_json()["state"], state)
        self.assertEqual(self.client.get("/config").get_json(), VALID_CONFIG)
        self.assertEqual(
            self.runtime_config_path.read_bytes(),
            original_contents,
        )


if __name__ == "__main__":
    unittest.main()
