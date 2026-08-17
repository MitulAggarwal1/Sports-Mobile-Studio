#!/usr/bin/env python3

from __future__ import annotations

import json
import os
import socket
import subprocess
import tempfile
import threading
import time
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

from flask import Flask, jsonify, request, send_file

from device_identity import (
    DEFAULT_IDENTITY_PATH,
    DEFAULT_PAIRING_PATH,
    DeviceIdentity,
    ProvisioningError,
    load_identity,
    load_pairing_credential,
    update_identity_role,
)
from pairing_security import (
    DEFAULT_ACTION_PATH,
    ALLOWED_ACTIONS,
    PairingChallengeStore,
    write_pending_action,
)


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


def validate_camera_config(raw_config: Any) -> CameraConfig:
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

    return validate_camera_config(raw_config)


def persist_camera_config(config: CameraConfig, config_path: Path) -> None:
    parent_directory = config_path.parent
    if not parent_directory.is_dir():
        raise ConfigurationError(
            "Configuration directory does not exist: "
            f"{parent_directory}"
        )

    temporary_path: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="utf-8",
            dir=parent_directory,
            prefix=f".{config_path.name}.",
            suffix=".tmp",
            delete=False,
        ) as temporary_file:
            temporary_path = Path(temporary_file.name)
            json.dump(config.to_dict(), temporary_file, indent=2)
            temporary_file.write("\n")
            temporary_file.flush()
            os.fsync(temporary_file.fileno())

        os.replace(temporary_path, config_path)
    except OSError as error:
        raise ConfigurationError(
            f"Camera configuration could not be persisted: {error}"
        ) from error
    finally:
        if temporary_path is not None:
            try:
                temporary_path.unlink(missing_ok=True)
            except OSError:
                pass


CONFIG_PATH = Path(
    os.environ.get("GOLFCAM_CONFIG", str(DEFAULT_CONFIG_PATH))
)
CAMERA_CONFIG = load_camera_config(CONFIG_PATH)
config_lock = threading.Lock()

app = Flask(__name__)


# =============================================================================
# DEVICE CONFIGURATION
# =============================================================================

HOSTNAME = socket.gethostname()
CAMERA_ROLE = os.environ.get("CAMERA_ROLE", "face")
PORT = int(os.environ.get("GOLFCAM_PORT", "8080"))
IDENTITY_PATH = Path(
    os.environ.get("GOLFCAM_DEVICE_IDENTITY", str(DEFAULT_IDENTITY_PATH))
)
PAIRING_PATH = Path(
    os.environ.get("GOLFCAM_PAIRING_CREDENTIAL", str(DEFAULT_PAIRING_PATH))
)
PROVISION_ACTION_PATH = Path(
    os.environ.get("GOLFCAM_PROVISION_ACTION", str(DEFAULT_ACTION_PATH))
)
pairing_challenges = PairingChallengeStore()
identity_lock = threading.Lock()
try:
    DEVICE_IDENTITY: DeviceIdentity | None = load_identity(IDENTITY_PATH)
except ProvisioningError:
    DEVICE_IDENTITY = None


def identity_snapshot() -> DeviceIdentity | None:
    global DEVICE_IDENTITY
    with identity_lock:
        if DEVICE_IDENTITY is None:
            try:
                DEVICE_IDENTITY = load_identity(IDENTITY_PATH)
            except ProvisioningError:
                return None
        return DEVICE_IDENTITY


def effective_device_id() -> str:
    identity = identity_snapshot()
    return identity.deviceId if identity is not None else HOSTNAME


def effective_role() -> str:
    identity = identity_snapshot()
    return identity.role if identity is not None and identity.role else CAMERA_ROLE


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


def validate_file(
    path: Path,
    description: str,
    minimum_valid_file_size: int | None = None,
) -> None:
    if not path.exists():
        raise RuntimeError(f"{description} was not created.")

    file_size = path.stat().st_size

    if minimum_valid_file_size is None:
        with config_lock:
            minimum_valid_file_size = (
                CAMERA_CONFIG.recording.minimumValidFileSize
            )

    if file_size < minimum_valid_file_size:
        raise RuntimeError(
            f"{description} is unexpectedly small: "
            f"{file_size} bytes."
        )


# =============================================================================
# RECORDING WORKER
# =============================================================================


def build_rpicam_vid_command(
    duration_ms: int,
    config: CameraConfig | None = None,
) -> list[str]:
    if config is None:
        with config_lock:
            config = CAMERA_CONFIG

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
        with state_lock:
            camera_state["state"] = "recording"
            camera_state["error"] = None
            camera_state["recordingStartedAt"] = time.time()
            camera_state["recordingFinishedAt"] = None

            with config_lock:
                recording_config = CAMERA_CONFIG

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

        camera_command = build_rpicam_vid_command(
            duration_ms,
            recording_config,
        )

        run_command(
            camera_command,
            timeout=(duration_ms // 1000) + 20,
        )

        validate_file(
            H264_FILE,
            "The raw H264 recording",
            recording_config.recording.minimumValidFileSize,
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
            recording_config.recording.minimumValidFileSize,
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
            recording_config.recording.minimumValidFileSize,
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


@app.get("/device")
def device_identity():
    identity = identity_snapshot()
    if identity is None:
        return jsonify({"message": "Device identity is unavailable."}), 503
    return jsonify(identity.to_dict())


@app.get("/provision/challenge")
def provisioning_challenge():
    identity = identity_snapshot()
    purpose = request.args.get("purpose", "")
    if identity is None:
        return jsonify({"message": "Device identity is unavailable."}), 503
    if purpose not in ALLOWED_ACTIONS:
        return jsonify({"message": "Unsupported provisioning action."}), 400
    try:
        load_pairing_credential(PAIRING_PATH)
    except ProvisioningError:
        return jsonify({"message": "Pairing is not initialized."}), 503
    return jsonify(pairing_challenges.issue(purpose, identity.deviceId))


def accept_authenticated_provisioning_action(action: str):
    identity = identity_snapshot()
    body = request.get_json(silent=True)
    if identity is None:
        return jsonify({"accepted": False, "message": "Device identity is unavailable."}), 503
    if not isinstance(body, dict) or set(body) != {"deviceId", "nonce", "proof"}:
        return jsonify({"accepted": False, "message": "Invalid authenticated request."}), 400
    try:
        credential = load_pairing_credential(PAIRING_PATH)
    except ProvisioningError:
        return jsonify({"accepted": False, "message": "Pairing is not initialized."}), 503
    if not pairing_challenges.verify(
        action,
        body.get("deviceId"),
        body.get("nonce"),
        body.get("proof"),
        credential,
    ):
        return jsonify({"accepted": False, "message": "Pairing proof was rejected."}), 403
    with state_lock:
        current_state = camera_state["state"]
    if current_state in {"recording", "processing"}:
        return jsonify({
            "accepted": False,
            "message": "The camera is busy; try again when recording and processing finish.",
            "state": current_state,
        }), 409
    try:
        write_pending_action(action, identity.deviceId, PROVISION_ACTION_PATH)
    except (OSError, ProvisioningError):
        return jsonify({"accepted": False, "message": "Could not schedule provisioning mode."}), 500
    return jsonify({
        "accepted": True,
        "deviceId": identity.deviceId,
        "action": action,
        "state": "transitioning_to_setup",
    }), 202


@app.post("/provision/enter-setup")
def enter_provisioning_setup():
    return accept_authenticated_provisioning_action("enter-setup")


@app.post("/provision/factory-reset")
def factory_reset():
    return accept_authenticated_provisioning_action("factory-reset")


@app.put("/device/role")
def update_device_role():
    global DEVICE_IDENTITY

    body = request.get_json(silent=True)
    if not isinstance(body, dict) or set(body) != {"role"}:
        return jsonify(
            {"updated": False, "message": "Request must contain only 'role'."}
        ), 400
    role = body["role"]
    if role not in {"face", "dtl", None}:
        return jsonify(
            {"updated": False, "message": "role must be 'face', 'dtl', or null."}
        ), 400

    with state_lock:
        current_state = camera_state["state"]
        if current_state in {"recording", "processing"}:
            return jsonify(
                {
                    "updated": False,
                    "message": "Role cannot be changed while the camera is busy.",
                    "state": current_state,
                }
            ), 409
        with identity_lock:
            try:
                updated = update_identity_role(IDENTITY_PATH, role)
            except ProvisioningError as error:
                return jsonify({"updated": False, "message": str(error)}), 500
            DEVICE_IDENTITY = updated

    return jsonify({"updated": True, "device": updated.to_dict()})


@app.get("/config")
def config():
    with config_lock:
        config_snapshot = CAMERA_CONFIG

    return jsonify(config_snapshot.to_dict())


@app.put("/config")
def update_config():
    global CAMERA_CONFIG

    with state_lock:
        current_state = camera_state["state"]
        if current_state in {"recording", "processing"}:
            return jsonify(
                {
                    "updated": False,
                    "message": (
                        "Configuration cannot be changed while "
                        "the camera is busy."
                    ),
                    "state": current_state,
                }
            ), 409

        try:
            requested_config = validate_camera_config(
                request.get_json(silent=True)
            )
        except ConfigurationError as error:
            return jsonify(
                {
                    "updated": False,
                    "message": str(error),
                }
            ), 400

        with config_lock:
            try:
                persist_camera_config(requested_config, CONFIG_PATH)
            except ConfigurationError as error:
                return jsonify(
                    {
                        "updated": False,
                        "message": str(error),
                    }
                ), 500

            CAMERA_CONFIG = requested_config

    return jsonify(
        {
            "updated": True,
            "config": requested_config.to_dict(),
        }
    )


@app.get("/health")
def health():
    return jsonify(
        {
            "ok": True,
            "hostname": HOSTNAME,
            "role": effective_role(),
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
            "deviceId": effective_device_id(),
            "hostname": HOSTNAME,
            "role": effective_role(),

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
            "deviceId": effective_device_id(),
            "role": effective_role(),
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
            "deviceId": effective_device_id(),
            "role": effective_role(),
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
        download_name=f"{effective_role()}-latest.mp4",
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
