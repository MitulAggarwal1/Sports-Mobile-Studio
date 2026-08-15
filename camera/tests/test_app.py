import json
import os
import sys
import tempfile
import unittest
from pathlib import Path


CAMERA_DIRECTORY = Path(__file__).resolve().parents[1]
DEFAULT_CONFIG = CAMERA_DIRECTORY / "config" / "default.json"
sys.path.insert(0, str(CAMERA_DIRECTORY / "src"))
os.environ["GOLFCAM_CONFIG"] = str(DEFAULT_CONFIG)

from app import (  # noqa: E402
    ConfigurationError,
    app,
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

    def test_config_endpoint_returns_effective_config(self):
        with app.test_client() as client:
            response = client.get("/config")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.get_json(), VALID_CONFIG)


if __name__ == "__main__":
    unittest.main()
