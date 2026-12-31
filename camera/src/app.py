#!/usr/bin/env python3

from __future__ import annotations

import json
import os
import signal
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
    DeviceIdentity,
    ProvisioningError,
    load_identity,
    update_identity_role,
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

MIN_DURATION_MS = 1_000
MAX_DURATION_MS = 60_000
MAX_MANUAL_DURATION_SECONDS = 30 * 60

# =============================================================================
# CAMERA STATE
# =============================================================================

state_lock = threading.Lock()
recording_stop_requested = threading.Event()

camera_state: dict[str, Any] = {
    "state": "ready",
    "error": None,
    "recordingStartedAt": None,
    "firstFrameCapturedAt": None,
    "previewError": None,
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


# The polkit rule grants golf only start/stop of this specific unit.
PREVIEW_UNIT = "mediamtx.service"


def preview_systemctl(action: str) -> str:
    command = ["/usr/bin/systemctl", "--no-ask-password", action, PREVIEW_UNIT]
    if action == "show":
        command += ["--property=LoadState,ActiveState,SubState,MainPID"]
    try:
        return run_command(command, timeout=7).stdout
    except subprocess.CalledProcessError as error:
        reason = (error.stderr or "").strip() or f"exit {error.returncode}"
    except (OSError, subprocess.TimeoutExpired) as error:
        reason = str(error)
    raise RuntimeError(f"MediaMTX {action} failed: {reason}")


def check_preview_service(running: bool) -> None:
    info = preview_systemctl("show")
    fields = dict(line.split("=", 1) for line in info.splitlines() if "=" in line)
    state = fields.get("ActiveState"), fields.get("SubState")
    pid = fields.get("MainPID", "")
    expected = ("active", "running") if running else ("inactive", "dead")
    if (fields.get("LoadState") != "loaded" or state != expected or
            not pid.isdecimal() or (int(pid) > 0) != running):
        raise RuntimeError(
            f"MediaMTX did not reach {expected[0]}/{expected[1]}: {info.strip()}"
        )


def stop_rtsp_preview() -> None:
    # systemctl waits for the stop job, including the service's control group.
    preview_systemctl("stop")
    check_preview_service(False)


def start_rtsp_preview() -> None:
    preview_systemctl("start")
    # Type=simple may be active before the listener opens. OPTIONS does not
    # request the on-demand camera source or compete with a future recording.
    deadline = time.monotonic() + 4
    while True:
        try:
            with socket.create_connection(("127.0.0.1", 8554), timeout=0.5) as stream:
                stream.sendall(b"OPTIONS rtsp://127.0.0.1:8554/preview RTSP/1.0\r\nCSeq: 1\r\n\r\n")
                with stream.makefile("rb") as response:
                    if not response.readline(256).startswith(b"RTSP/1.0 200 "):
                        raise OSError("RTSP OPTIONS rejected")
            break
        except OSError as error:
            if time.monotonic() >= deadline:
                raise RuntimeError(f"MediaMTX RTSP listener unavailable: {error}") from error
            time.sleep(0.15)
    check_preview_service(True)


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
    duration_ms: int | None,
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
        str(duration_ms if duration_ms is not None else 0),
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
        "--metadata",
        str(PTS_FILE.with_suffix(".metadata.json")),
        "--metadata-format",
        "json",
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


def run_recording_process(
    command: list[str],
    duration_ms: int | None,
) -> None:
    timeout_seconds = (
        (duration_ms / 1000) + 20
        if duration_ms is not None
        else MAX_MANUAL_DURATION_SECONDS
    )
    deadline = time.monotonic() + timeout_seconds
    with tempfile.TemporaryFile(mode="w+") as error_log:
        recording_started_at = time.time()
        process = subprocess.Popen(
            command,
            stdout=subprocess.DEVNULL,
            stderr=error_log,
            text=True,
        )
        with state_lock:
            camera_state["recordingStartedAt"] = recording_started_at
        try:
            while process.poll() is None:
                stop_requested = recording_stop_requested.wait(0.1)
                safeguard_reached = (
                    duration_ms is None and time.monotonic() >= deadline
                )
                if stop_requested or safeguard_reached:
                    process.send_signal(signal.SIGINT)
                    try:
                        process.wait(timeout=20)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait(timeout=5)
                    break
                if duration_ms is not None and time.monotonic() >= deadline:
                    process.kill()
                    process.wait(timeout=5)
                    raise subprocess.TimeoutExpired(command, timeout_seconds)

            return_code = process.returncode
            if return_code not in {0, -signal.SIGINT, 128 + signal.SIGINT}:
                error_log.seek(0)
                raise subprocess.CalledProcessError(
                    return_code,
                    command,
                    stderr=error_log.read(),
                )
        finally:
            # Only reap the child this worker launched, including on I/O errors.
            if process.poll() is None:
                process.kill()
                process.wait(timeout=5)


def read_first_frame_timestamp(metadata_path, pts_path):
    import json
    import math

    try:
        metadata = json.loads(metadata_path.read_text())
        pts = [
            float(line)
            for line in pts_path.read_text().splitlines()
            if line.strip() and not line.startswith("#")
        ]

        if len(metadata) != len(pts) or len(pts) < 2:
            raise ValueError("Frame metadata and PTS counts differ")

        wall = [int(frame["FrameWallClock"]) for frame in metadata]

        if not all(math.isfinite(p) for p in pts):
            raise ValueError("Invalid presentation timestamps")

        if not 10**18 <= wall[0] < 4 * 10**18:
            raise ValueError("Unexpected wall-clock timestamp units")

        if abs(pts[0]) > 0.001:
            raise ValueError("Unexpected first presentation timestamp")

        if any(b <= a for a, b in zip(wall, wall[1:])):
            raise ValueError("Non-monotonic wall-clock timestamps")

        error_ms = max(
            abs((w - wall[0]) / 1e6 - p)
            for w, p in zip(wall, pts)
        )

        if error_ms > 1.0:
            raise ValueError("Frame timing discrepancy exceeds 1 ms")

        return wall[0] / 1e9

    except (OSError, ValueError, TypeError, KeyError, OverflowError) as error:
        print(f"Frame timestamp unavailable: {error}", flush=True)
        return None


def recording_worker(duration_ms: int | None) -> None:
    failure = None
    preview_error = None
    try:
        stop_rtsp_preview()
        if recording_stop_requested.is_set():
            raise RuntimeError("Recording cancelled during preview release.")
        with config_lock:
            recording_config = CAMERA_CONFIG

        RECORDINGS_DIRECTORY.mkdir(
            parents=True,
            exist_ok=True,
        )

        delete_previous_recording_files()
        PTS_FILE.with_suffix(".metadata.json").unlink(missing_ok=True)

        camera_command = build_rpicam_vid_command(
            duration_ms,
            recording_config,
        )

        run_recording_process(camera_command, duration_ms)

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

        first_frame = read_first_frame_timestamp(
            PTS_FILE.with_suffix(".metadata.json"), PTS_FILE
        )
        with state_lock:
            camera_state["firstFrameCapturedAt"] = first_frame

    except subprocess.TimeoutExpired as error:
        failure = f"A recording command timed out: {error}"
    except subprocess.CalledProcessError as error:
        failure = (error.stderr or "").strip() or str(error)
    except Exception as error:
        failure = str(error) or type(error).__name__
    finally:
        # Keep the capture reserved through restoration. A second worker must
        # never stop the service while the first worker is about to start it.
        try:
            start_rtsp_preview()
        except Exception as error:
            preview_error = f"Preview restoration failed: {error}"
            app.logger.error(preview_error)
            if failure:
                failure = f"{failure}. {preview_error}"
        with state_lock:
            camera_state["previewError"] = preview_error
        # Completed videos remain downloadable even if only preview failed.
        set_state("error" if failure else "ready", failure)


# =============================================================================
# REST API
# =============================================================================


@app.get("/device")
def device_identity():
    identity = identity_snapshot()
    if identity is None:
        return jsonify({"message": "Device identity is unavailable."}), 503
    return jsonify(identity.to_dict())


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

    def size_if_present(path: Path) -> int | None:
        try:
            return path.stat().st_size
        except FileNotFoundError:
            return None

    mp4_size = size_if_present(MP4_FILE)
    h264_size = size_if_present(H264_FILE)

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

            "firstFrameCapturedAt": snapshot["firstFrameCapturedAt"],
            "previewError": snapshot["previewError"],
            "recordingActive": (
                snapshot["state"] == "recording"
                and snapshot["recordingStartedAt"] is not None
                and (h264_size or 0) > 0
            ),
            "recordingFinishedAt": snapshot[
                "recordingFinishedAt"
            ],

            "latestAvailable": mp4_size is not None,
            "latestSizeBytes": mp4_size or 0,
            "rawRecordingAvailable": h264_size is not None,

            "batteryPercent": None,

            "apiVersion": "1.0",
        }
    )


def start_recording(duration_ms: int | None):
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
        recording_stop_requested.clear()
        camera_state["state"] = "recording"
        camera_state["error"] = None
        camera_state["previewError"] = None
        camera_state["recordingStartedAt"] = None
        camera_state["firstFrameCapturedAt"] = None
        camera_state["recordingFinishedAt"] = None

    recording_thread = threading.Thread(
        target=recording_worker,
        args=(duration_ms,),
        daemon=True,
    )
    try:
        recording_thread.start()
    except Exception as error:
        set_state("error", str(error))
        raise

    response = {
        "accepted": True,
        "deviceId": effective_device_id(),
        "role": effective_role(),
        "mode": "manual" if duration_ms is None else "timed",
    }
    if duration_ms is not None:
        response["durationMs"] = duration_ms
    return jsonify(response), 202


@app.post("/record/start")
def record_start():
    return start_recording(None)


@app.post("/record/stop")
def record_stop():
    with state_lock:
        current_state = camera_state["state"]
        failure = camera_state["error"]
        if current_state == "recording":
            recording_stop_requested.set()

    if current_state == "recording":
        return jsonify(
            {
                "accepted": True,
                "message": "Recording stop requested.",
                "state": "recording",
            }
        ), 202
    if current_state == "processing":
        return jsonify(
            {
                "accepted": True,
                "message": "Recording is already finalizing.",
                "state": "processing",
            }
        ), 200
    return jsonify(
        {
            "accepted": False,
            "message": failure or "The camera is not recording.",
            "error": failure,
            "state": current_state,
        }
    ), 200


@app.post("/record")
def record():
    body = request.get_json(silent=True) or {}

    if "durationMs" not in body:
        return jsonify(
            {
                "accepted": False,
                "message": (
                    "durationMs is required for legacy timed recording; "
                    "use /record/start for manual recording."
                ),
            }
        ), 400

    try:
        duration_ms = int(body["durationMs"])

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

    return start_recording(duration_ms)


@app.get("/latest")
def latest():
    if not MP4_FILE.exists():
        return jsonify(
            {
                "available": False,
                "latestAvailable": False,
                "message": (
                    "No completed recording is available."
                ),
            }
        ), 404

    return jsonify(
        {
            "available": True,
            "latestAvailable": True,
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
