#!/usr/bin/env python3

from __future__ import annotations

import json
import os
import socket
import subprocess
import threading
import time
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

from flask import Flask, jsonify, request, send_file


DEFAULT_CONFIG_PATH = Path("/etc/golfcam/default.json")


class ConfigurationError(RuntimeError):
    """Raised when the camera configuration cannot be loaded or validated."""


@dataclass(frozen=True)
class RecordingConfig:
    width: int
    height: int
    fps: int
    bitrate: int
    sensorMode: str
    shutterUs: int | None
    denoise: str
    autofocusMode: str
    minimumValidFileSize: int


@dataclass(frozen=True)
class CameraConfig:
    recording: RecordingConfig

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


def _positive_integer(value: Any, field_name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value <= 0:
        raise ConfigurationError(
            f"Configuration field '{field_name}' must be a positive integer."
        )
    return value


def _non_empty_string(value: Any, field_name: str) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ConfigurationError(
            f"Configuration field '{field_name}' must be a non-empty string."
        )
    return value


def load_camera_config(config_path: str | Path | None = None) -> CameraConfig:
    path = Path(
        config_path
        if config_path is not None
        else os.environ.get("GOLFCAM_CONFIG", str(DEFAULT_CONFIG_PATH))
    )

    try:
        with path.open("r", encoding="utf-8") as config_file:
            raw_config = json.load(config_file)
    except FileNotFoundError as error:
        raise ConfigurationError(
            f"Camera configuration file does not exist: {path}"
        ) from error
    except json.JSONDecodeError as error:
        raise ConfigurationError(
            f"Camera configuration file contains invalid JSON: {path} "
            f"(line {error.lineno}, column {error.colno})"
        ) from error
    except OSError as error:
        raise ConfigurationError(
            f"Camera configuration file could not be read: {path}: {error}"
        ) from error

    if not isinstance(raw_config, dict):
        raise ConfigurationError("Configuration root must be a JSON object.")

    recording = raw_config.get("recording")
    if not isinstance(recording, dict):
        raise ConfigurationError(
            "Configuration field 'recording' must be a JSON object."
        )

    required_fields = (
        "width",
        "height",
        "fps",
        "bitrate",
        "sensorMode",
        "shutterUs",
        "denoise",
        "autofocusMode",
        "minimumValidFileSize",
    )
    missing_fields = [
        f"recording.{field}"
        for field in required_fields
        if field not in recording
    ]
    if missing_fields:
        raise ConfigurationError(
            "Missing required configuration field(s): "
            + ", ".join(missing_fields)
        )

    shutter_us = recording["shutterUs"]
    if shutter_us is not None:
        shutter_us = _positive_integer(shutter_us, "recording.shutterUs")

    return CameraConfig(
        recording=RecordingConfig(
            width=_positive_integer(recording["width"], "recording.width"),
            height=_positive_integer(recording["height"], "recording.height"),
            fps=_positive_integer(recording["fps"], "recording.fps"),
            bitrate=_positive_integer(
                recording["bitrate"], "recording.bitrate"
            ),
            sensorMode=_non_empty_string(
                recording["sensorMode"], "recording.sensorMode"
            ),
            shutterUs=shutter_us,
            denoise=_non_empty_string(
                recording["denoise"], "recording.denoise"
            ),
            autofocusMode=_non_empty_string(
                recording["autofocusMode"], "recording.autofocusMode"
            ),
            minimumValidFileSize=_positive_integer(
                recording["minimumValidFileSize"],
                "recording.minimumValidFileSize",
            ),
        )
    )


CONFIG_PATH = Path(
    os.environ.get("GOLFCAM_CONFIG", str(DEFAULT_CONFIG_PATH))
)
CAMERA_CONFIG = load_camera_config(CONFIG_PATH)

app = Flask(__name__)


# =============================================================================
# DEVICE CONFIGURATION
# =============================================================================

HOSTNAME = socket.gethostname()
CAMERA_ROLE = os.environ.get("CAMERA_ROLE", "face")
PORT = int(os.environ.get("GOLFCAM_PORT", "8080"))


# =============================================================================
# RECORDING FILES
# =============================================================================

RECORDINGS_DIRECTORY = Path("/home/golf/recordings")

H264_FILE = RECORDINGS_DIRECTORY / "latest.h264"
PTS_FILE = RECORDINGS_DIRECTORY / "latest.pts"
MKV_FILE = RECORDINGS_DIRECTORY / "latest.mkv"
MP4_FILE = RECORDINGS_DIRECTORY / "latest.mp4"


# =============================================================================
# RECORDING DURATION LIMITS
# =============================================================================

DEFAULT_DURATION_MS = 10_000
MIN_DURATION_MS = 1_000
MAX_DURATION_MS = 60_000

# =============================================================================
# CAMERA STATE
# =============================================================================

state_lock = threading.Lock()

camera_state: dict[str, Any] = {
    "state": "ready",
    "error": None,
    "recordingStartedAt": None,
    "recordingFinishedAt": None,
}


def set_state(state: str, error: str | None = None) -> None:
    with state_lock:
        camera_state["state"] = state
        camera_state["error"] = error

        if state == "recording":
            camera_state["recordingStartedAt"] = time.time()
            camera_state["recordingFinishedAt"] = None

        if state in {"ready", "error"}:
            camera_state["recordingFinishedAt"] = time.time()


def run_command(
    command: list[str],
    timeout: int | None = None,
) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        command,
        check=True,
        capture_output=True,
        text=True,
        timeout=timeout,
    )


def run_optional_command(command: list[str]) -> None:
    subprocess.run(
        command,
        check=False,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


# =============================================================================
# MEDIAMTX CONTROL
# =============================================================================

def stop_rtsp_preview() -> None:
    """
    Stop MediaMTX before recording so that rpicam-vid can use the camera.
    """
    run_optional_command(
        [
            "systemctl",
            "stop",
            "mediamtx.service",
        ]
    )

    time.sleep(0.7)


def start_rtsp_preview() -> None:
    """
    Restart MediaMTX after recording and MP4 conversion have finished.
    """
    run_optional_command(
        [
            "systemctl",
            "start",
            "mediamtx.service",
        ]
    )


# =============================================================================
# FILE MANAGEMENT
# =============================================================================

def delete_previous_recording_files() -> None:
    H264_FILE.unlink(missing_ok=True)
    PTS_FILE.unlink(missing_ok=True)
    MKV_FILE.unlink(missing_ok=True)
    MP4_FILE.unlink(missing_ok=True)


def validate_file(path: Path, description: str) -> None:
    if not path.exists():
        raise RuntimeError(f"{description} was not created.")

    file_size = path.stat().st_size

    if file_size < CAMERA_CONFIG.recording.minimumValidFileSize:
        raise RuntimeError(
            f"{description} is unexpectedly small: "
            f"{file_size} bytes."
        )


# =============================================================================
# RECORDING WORKER
# =============================================================================


def build_rpicam_vid_command(
    duration_ms: int,
    config: CameraConfig = CAMERA_CONFIG,
) -> list[str]:
    recording = config.recording
    command = [
        "rpicam-vid",
        "-n",
        "-t",
        str(duration_ms),
        "--mode",
        recording.sensorMode,
        "--width",
        str(recording.width),
        "--height",
        str(recording.height),
        "--framerate",
        str(recording.fps),
        "--bitrate",
        str(recording.bitrate),
        "--denoise",
        recording.denoise,
        "--autofocus-mode",
        recording.autofocusMode,
        "--level",
        "4.2",
        "--save-pts",
        str(PTS_FILE),
        "--inline",
        "-o",
        str(H264_FILE),
    ]

    if recording.shutterUs is not None:
        output_index = command.index("-o")
        command[output_index:output_index] = [
            "--shutter",
            str(recording.shutterUs),
        ]

    return command


def recording_worker(duration_ms: int) -> None:
    try:
        set_state("recording")

        RECORDINGS_DIRECTORY.mkdir(
            parents=True,
            exist_ok=True,
        )

        delete_previous_recording_files()

        # Stop the RTSP preview so the camera becomes available.
        stop_rtsp_preview()

        # Stop any abandoned rpicam-vid process from an earlier failure.
        run_optional_command(
            [
                "pkill",
                "-x",
                "rpicam-vid",
            ]
        )

        time.sleep(0.3)

        camera_command = build_rpicam_vid_command(duration_ms)

        run_command(
            camera_command,
            timeout=(duration_ms // 1000) + 20,
        )

        validate_file(
            H264_FILE,
            "The raw H264 recording",
        )

        if not PTS_FILE.exists() or PTS_FILE.stat().st_size == 0:
            raise RuntimeError(
                "The camera timestamp file was not created."
            )

        set_state("processing")

        # Combine the raw H264 video with the real camera timestamps.
        # This prevents the final video from playing too quickly.
        mkvmerge_command = [
            "mkvmerge",
            "-o",
            str(MKV_FILE),

            "--timecodes",
            f"0:{PTS_FILE}",

            str(H264_FILE),
        ]

        run_command(
            mkvmerge_command,
            timeout=60,
        )

        validate_file(
            MKV_FILE,
            "The timestamped MKV recording",
        )

        # Convert the timestamped MKV into MP4 without re-encoding.
        # Do not add -framerate here. The real timestamps are preserved.
        ffmpeg_command = [
            "ffmpeg",
            "-y",

            "-i",
            str(MKV_FILE),

            "-c:v",
            "copy",

            "-movflags",
            "+faststart",

            str(MP4_FILE),
        ]

        run_command(
            ffmpeg_command,
            timeout=90,
        )

        validate_file(
            MP4_FILE,
            "The final MP4 recording",
        )

        set_state("ready")

    except subprocess.TimeoutExpired as error:
        set_state(
            "error",
            f"A recording command timed out: {error}",
        )

    except subprocess.CalledProcessError as error:
        error_message = (
            error.stderr.strip()
            if error.stderr
            else str(error)
        )

        set_state(
            "error",
            error_message,
        )

    except Exception as error:
        set_state(
            "error",
            str(error),
        )

    finally:
        # Always restore the live preview service, even if recording fails.
        start_rtsp_preview()


# =============================================================================
# REST API
# =============================================================================


@app.get("/config")
def config():
    return jsonify(CAMERA_CONFIG.to_dict())


@app.get("/health")
def health():
    return jsonify(
        {
            "ok": True,
            "hostname": HOSTNAME,
            "role": CAMERA_ROLE,
            "apiVersion": "1.0",
        }
    )


@app.get("/status")
def status():
    with state_lock:
        snapshot = dict(camera_state)

    mp4_exists = MP4_FILE.exists()
    h264_exists = H264_FILE.exists()

    return jsonify(
        {
            "deviceId": HOSTNAME,
            "hostname": HOSTNAME,
            "role": CAMERA_ROLE,

            "state": snapshot["state"],
            "ready": snapshot["state"] == "ready",
            "busy": snapshot["state"] in {
                "recording",
                "processing",
            },

            "error": snapshot["error"],

            "recordingStartedAt": snapshot[
                "recordingStartedAt"
            ],

            "recordingFinishedAt": snapshot[
                "recordingFinishedAt"
            ],

            "latestAvailable": mp4_exists,

            "latestSizeBytes": (
                MP4_FILE.stat().st_size
                if mp4_exists
                else 0
            ),

            "rawRecordingAvailable": h264_exists,

            "batteryPercent": None,

            "apiVersion": "1.0",
        }
    )


@app.post("/record")
def record():
    with state_lock:
        current_state = camera_state["state"]

    if current_state in {"recording", "processing"}:
        return jsonify(
            {
                "accepted": False,
                "message": "The camera is currently busy.",
                "state": current_state,
            }
        ), 409

    body = request.get_json(silent=True) or {}

    try:
        duration_ms = int(
            body.get(
                "durationMs",
                DEFAULT_DURATION_MS,
            )
        )

    except (TypeError, ValueError):
        return jsonify(
            {
                "accepted": False,
                "message": "durationMs must be an integer.",
            }
        ), 400

    duration_ms = max(
        MIN_DURATION_MS,
        min(
            duration_ms,
            MAX_DURATION_MS,
        ),
    )

    recording_thread = threading.Thread(
        target=recording_worker,
        args=(duration_ms,),
        daemon=True,
    )

    recording_thread.start()

    return jsonify(
        {
            "accepted": True,
            "deviceId": HOSTNAME,
            "role": CAMERA_ROLE,
            "durationMs": duration_ms,
        }
    ), 202


@app.get("/latest")
def latest():
    if not MP4_FILE.exists():
        return jsonify(
            {
                "available": False,
                "message": (
                    "No completed recording is available."
                ),
            }
        ), 404

    return jsonify(
        {
            "available": True,
            "deviceId": HOSTNAME,
            "role": CAMERA_ROLE,
            "filename": MP4_FILE.name,
            "sizeBytes": MP4_FILE.stat().st_size,
            "downloadPath": "/download/latest",
        }
    )


@app.get("/download/latest")
def download_latest():
    if not MP4_FILE.exists():
        return jsonify(
            {
                "available": False,
                "message": (
                    "No completed recording is available."
                ),
            }
        ), 404

    return send_file(
        MP4_FILE,
        mimetype="video/mp4",
        as_attachment=True,
        download_name=f"{CAMERA_ROLE}-latest.mp4",
        conditional=True,
    )


@app.post("/reset")
def reset():
    with state_lock:
        current_state = camera_state["state"]

    if current_state in {"recording", "processing"}:
        return jsonify(
            {
                "reset": False,
                "message": (
                    "Cannot reset while the camera is busy."
                ),
            }
        ), 409

    delete_previous_recording_files()
    set_state("ready")

    return jsonify(
        {
            "reset": True,
            "message": "Previous recordings were deleted.",
        }
    )


# =============================================================================
# APPLICATION START
# =============================================================================

if __name__ == "__main__":
    RECORDINGS_DIRECTORY.mkdir(
        parents=True,
        exist_ok=True,
    )

    app.run(
        host="0.0.0.0",
        port=PORT,
        debug=False,
        threaded=True,
    )
