"""Lightweight post-recording swing detection based on frame differences."""

from __future__ import annotations

import csv
import json
import math
import subprocess
import tempfile
import threading
import time
from collections import deque
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any, Iterator, Sequence

import cv2
import numpy as np


class SwingDetectionError(RuntimeError):
    """Raised when a recording cannot be decoded or analyzed."""


@dataclass(frozen=True)
class RegionOfInterest:
    """Normalized golfer region, measured from the top-left of the frame."""

    x: float = 0.0
    y: float = 0.0
    width: float = 1.0
    height: float = 1.0

    def __post_init__(self) -> None:
        values = (self.x, self.y, self.width, self.height)
        if not all(math.isfinite(value) for value in values):
            raise ValueError("ROI coordinates must be finite numbers")
        if self.x < 0 or self.y < 0 or self.width <= 0 or self.height <= 0:
            raise ValueError("ROI x/y must be non-negative and size must be positive")
        if self.x + self.width > 1 or self.y + self.height > 1:
            raise ValueError("ROI must fit within normalized frame coordinates")


@dataclass(frozen=True)
class DetectorConfig:
    backend: str = "ffmpeg"
    analysis_width: int = 320
    analysis_fps: float = 10.0
    blur_kernel_size: int = 5
    pixel_difference_threshold: int = 20
    smoothing_seconds: float = 0.3
    motion_threshold: float = 0.015
    min_region_seconds: float = 0.5
    max_region_seconds: float = 5.0
    merge_gap_seconds: float = 0.5
    score_saturation: float = 0.12
    roi: RegionOfInterest = RegionOfInterest()
    ffmpeg_executable: str = "ffmpeg"
    ffprobe_executable: str = "ffprobe"
    ffmpeg_timeout_seconds: float | None = None

    def __post_init__(self) -> None:
        if self.backend not in {"ffmpeg", "opencv"}:
            raise ValueError("backend must be 'ffmpeg' or 'opencv'")
        if self.analysis_width <= 0 or self.analysis_fps <= 0:
            raise ValueError("analysis_width and analysis_fps must be positive")
        if self.blur_kernel_size <= 0 or self.blur_kernel_size % 2 == 0:
            raise ValueError("blur_kernel_size must be a positive odd integer")
        if not 0 <= self.pixel_difference_threshold <= 255:
            raise ValueError("pixel_difference_threshold must be between 0 and 255")
        if self.smoothing_seconds < 0 or self.motion_threshold < 0:
            raise ValueError(
                "smoothing_seconds and motion_threshold cannot be negative"
            )
        if self.min_region_seconds < 0 or self.max_region_seconds <= 0:
            raise ValueError("region durations must be positive")
        if self.min_region_seconds > self.max_region_seconds:
            raise ValueError("min_region_seconds cannot exceed max_region_seconds")
        if self.merge_gap_seconds < 0 or self.score_saturation <= 0:
            raise ValueError(
                "merge_gap_seconds must be non-negative and score_saturation positive"
            )
        if not self.ffmpeg_executable or not self.ffprobe_executable:
            raise ValueError("FFmpeg and FFprobe executable names cannot be empty")
        if self.ffmpeg_timeout_seconds is not None and self.ffmpeg_timeout_seconds <= 0:
            raise ValueError("ffmpeg_timeout_seconds must be positive when supplied")


@dataclass(frozen=True)
class MotionSample:
    seconds: float
    raw_score: float
    smoothed_score: float


@dataclass(frozen=True)
class VideoMetadata:
    width: int
    height: int
    duration_seconds: float


def _round_seconds(value: float) -> float:
    return round(float(value), 3)


def _candidate(
    samples: Sequence[MotionSample], config: DetectorConfig
) -> dict[str, float]:
    peak = max(samples, key=lambda sample: (sample.smoothed_score, -sample.seconds))
    score = min(1.0, peak.smoothed_score / config.score_saturation)
    return {
        "startSeconds": _round_seconds(samples[0].seconds),
        "endSeconds": _round_seconds(samples[-1].seconds),
        "peakMotionSeconds": _round_seconds(peak.seconds),
        "score": round(score, 4),
    }


def extract_candidates(
    samples: Sequence[MotionSample], config: DetectorConfig | None = None
) -> list[dict[str, float]]:
    """Deterministically turn an ordered, smoothed motion series into windows."""

    config = config or DetectorConfig()
    if any(right.seconds < left.seconds for left, right in zip(samples, samples[1:])):
        raise ValueError("motion samples must be ordered by timestamp")

    active_regions: list[list[MotionSample]] = []
    current: list[MotionSample] = []
    for sample in samples:
        if sample.smoothed_score >= config.motion_threshold:
            current.append(sample)
        elif current:
            active_regions.append(current)
            current = []
    if current:
        active_regions.append(current)

    merged: list[list[MotionSample]] = []
    for region in active_regions:
        if (
            merged
            and region[0].seconds - merged[-1][-1].seconds <= config.merge_gap_seconds
        ):
            merged[-1].extend(region)
        else:
            merged.append(list(region))

    candidates: list[dict[str, float]] = []
    sample_period = 1.0 / config.analysis_fps
    for region in merged:
        duration = region[-1].seconds - region[0].seconds + sample_period
        if config.min_region_seconds <= duration <= config.max_region_seconds:
            candidates.append(_candidate(region, config))
    return candidates


def _smooth_scores(
    raw_samples: Sequence[tuple[float, float]], config: DetectorConfig
) -> list[MotionSample]:
    window_size = max(1, round(config.smoothing_seconds * config.analysis_fps))
    window: deque[float] = deque()
    window_total = 0.0
    result: list[MotionSample] = []
    for seconds, raw_score in raw_samples:
        window.append(raw_score)
        window_total += raw_score
        if len(window) > window_size:
            window_total -= window.popleft()
        result.append(MotionSample(seconds, raw_score, window_total / len(window)))
    return result


def _roi_bounds(frame: Any, roi: RegionOfInterest) -> tuple[int, int, int, int]:
    height, width = frame.shape[:2]
    left = min(width - 1, int(round(roi.x * width)))
    top = min(height - 1, int(round(roi.y * height)))
    right = max(left + 1, min(width, int(round((roi.x + roi.width) * width))))
    bottom = max(top + 1, min(height, int(round((roi.y + roi.height) * height))))
    return left, top, right, bottom


def _prepare_frame(frame: Any, config: DetectorConfig) -> Any:
    height, width = frame.shape[:2]
    target_width = min(width, config.analysis_width)
    target_height = max(1, round(height * target_width / width))
    if (target_width, target_height) != (width, height):
        frame = cv2.resize(
            frame, (target_width, target_height), interpolation=cv2.INTER_AREA
        )
    left, top, right, bottom = _roi_bounds(frame, config.roi)
    gray = cv2.cvtColor(frame[top:bottom, left:right], cv2.COLOR_BGR2GRAY)
    return cv2.GaussianBlur(gray, (config.blur_kernel_size,) * 2, 0)


def _prepare_gray_frame(frame: np.ndarray, config: DetectorConfig) -> np.ndarray:
    """Apply only ROI and blur to FFmpeg-prepared grayscale frames."""

    if frame.ndim != 2:
        raise SwingDetectionError("FFmpeg returned a frame that is not grayscale")
    left, top, right, bottom = _roi_bounds(frame, config.roi)
    return cv2.GaussianBlur(
        frame[top:bottom, left:right], (config.blur_kernel_size,) * 2, 0
    )


def _motion_samples(
    frames: Iterator[tuple[float, np.ndarray]], config: DetectorConfig
) -> tuple[list[tuple[float, float]], int]:
    raw_samples: list[tuple[float, float]] = []
    previous = None
    frame_count = 0
    for frame_seconds, prepared in frames:
        frame_count += 1
        if previous is not None:
            difference = cv2.absdiff(prepared, previous)
            changed = cv2.threshold(
                difference,
                config.pixel_difference_threshold,
                255,
                cv2.THRESH_BINARY,
            )[1]
            raw_samples.append(
                (frame_seconds, cv2.countNonZero(changed) / changed.size)
            )
        previous = prepared
    return raw_samples, frame_count


def _scaled_dimensions(metadata: VideoMetadata, analysis_width: int) -> tuple[int, int]:
    width = min(metadata.width, analysis_width)
    height = max(2, round((metadata.height * width / metadata.width) / 2) * 2)
    return width, height


def _probe_video(path: Path, config: DetectorConfig) -> VideoMetadata:
    command = [
        config.ffprobe_executable,
        "-v",
        "error",
        "-select_streams",
        "v:0",
        "-show_entries",
        "stream=width,height,duration:format=duration",
        "-of",
        "json",
        str(path),
    ]
    try:
        completed = subprocess.run(
            command,
            check=False,
            capture_output=True,
            text=True,
            timeout=30,
        )
    except FileNotFoundError as exc:
        raise SwingDetectionError(
            f"FFprobe executable was not found: {config.ffprobe_executable}"
        ) from exc
    except subprocess.TimeoutExpired as exc:
        raise SwingDetectionError(f"FFprobe timed out while reading: {path}") from exc
    if completed.returncode != 0:
        detail = completed.stderr.strip() or "unknown FFprobe error"
        raise SwingDetectionError(f"FFprobe could not read video: {detail}")
    try:
        payload = json.loads(completed.stdout)
        stream = payload["streams"][0]
        width = int(stream["width"])
        height = int(stream["height"])
        raw_duration = payload.get("format", {}).get("duration") or stream.get(
            "duration"
        )
        duration = float(raw_duration)
    except (KeyError, IndexError, TypeError, ValueError, json.JSONDecodeError) as exc:
        raise SwingDetectionError(
            f"FFprobe returned incomplete video metadata for: {path}"
        ) from exc
    if width <= 0 or height <= 0 or not math.isfinite(duration) or duration <= 0:
        raise SwingDetectionError(f"Video metadata is invalid: {path}")
    return VideoMetadata(width, height, duration)


def _format_rate(rate: float) -> str:
    return format(rate, ".12g")


def _build_ffmpeg_command(
    path: Path,
    config: DetectorConfig,
    output_width: int,
    output_height: int,
) -> list[str]:
    filters = (
        f"setpts=PTS-STARTPTS,fps={_format_rate(config.analysis_fps)},"
        f"scale={output_width}:{output_height}:flags=area,format=gray"
    )
    return [
        config.ffmpeg_executable,
        "-nostdin",
        "-hide_banner",
        "-loglevel",
        "error",
        "-i",
        str(path),
        "-map",
        "0:v:0",
        "-an",
        "-sn",
        "-dn",
        "-vf",
        filters,
        "-f",
        "rawvideo",
        "-pix_fmt",
        "gray",
        "-",
    ]


def _read_raw_frame(stream: Any, frame_size: int) -> bytes | None:
    chunks: list[bytes] = []
    remaining = frame_size
    while remaining:
        chunk = stream.read(remaining)
        if not chunk:
            break
        chunks.append(chunk)
        remaining -= len(chunk)
    if remaining == frame_size:
        return None
    if remaining:
        raise SwingDetectionError(
            f"FFmpeg output ended with a partial raw frame ({frame_size - remaining}/{frame_size} bytes)"
        )
    return b"".join(chunks)


def _stderr_text(stderr_file: Any) -> str:
    stderr_file.seek(0)
    return stderr_file.read().decode("utf-8", errors="replace").strip()


def _stop_process(process: Any) -> None:
    try:
        if process.poll() is None:
            process.terminate()
        process.wait(timeout=2)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=2)
    except OSError:
        # The process may exit between poll() and terminate().
        pass


def _ffmpeg_motion_samples(
    path: Path, config: DetectorConfig, metadata: VideoMetadata
) -> tuple[list[tuple[float, float]], int]:
    width, height = _scaled_dimensions(metadata, config.analysis_width)
    command = _build_ffmpeg_command(path, config, width, height)
    stderr_file = tempfile.TemporaryFile()
    process = None
    timeout_timer = None
    timed_out = threading.Event()
    completed_normally = False
    try:
        try:
            process = subprocess.Popen(
                command,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE,
                stderr=stderr_file,
                shell=False,
            )
        except FileNotFoundError as exc:
            raise SwingDetectionError(
                f"FFmpeg executable was not found: {config.ffmpeg_executable}"
            ) from exc
        if process.stdout is None:
            raise SwingDetectionError("FFmpeg stdout pipe could not be created")

        timeout_seconds = config.ffmpeg_timeout_seconds or max(
            30.0, metadata.duration_seconds * 20.0 + 10.0
        )

        def stop_for_timeout() -> None:
            timed_out.set()
            try:
                if process.poll() is None:
                    process.kill()
            except OSError:
                # A concurrent normal exit needs no cleanup.
                pass

        timeout_timer = threading.Timer(timeout_seconds, stop_for_timeout)
        timeout_timer.daemon = True
        timeout_timer.start()

        frame_size = width * height

        def frames() -> Iterator[tuple[float, np.ndarray]]:
            frame_index = 0
            while True:
                raw_frame = _read_raw_frame(process.stdout, frame_size)
                if raw_frame is None:
                    break
                frame = np.frombuffer(raw_frame, dtype=np.uint8).reshape(height, width)
                yield (
                    frame_index / config.analysis_fps,
                    _prepare_gray_frame(frame, config),
                )
                frame_index += 1

        raw_samples, frame_count = _motion_samples(frames(), config)
        process.stdout.close()
        return_code = process.wait(timeout=30)
        completed_normally = True
        if timed_out.is_set():
            raise SwingDetectionError(
                f"FFmpeg timed out after {round(timeout_seconds, 1)} seconds"
            )
        if return_code != 0:
            detail = _stderr_text(stderr_file) or "unknown FFmpeg error"
            raise SwingDetectionError(f"FFmpeg failed: {detail}")
        if frame_count == 0:
            raise SwingDetectionError(f"FFmpeg decoded no frames from: {path}")
        return raw_samples, frame_count
    finally:
        if timeout_timer is not None:
            timeout_timer.cancel()
        if process is not None and not completed_normally:
            if process.stdout is not None:
                process.stdout.close()
            _stop_process(process)
        stderr_file.close()


def _write_debug_output(
    directory: Path,
    samples: Sequence[MotionSample],
    result: dict[str, Any],
) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    with (directory / "motion_scores.csv").open(
        "w", newline="", encoding="utf-8"
    ) as handle:
        writer = csv.DictWriter(
            handle, fieldnames=("seconds", "rawScore", "smoothedScore")
        )
        writer.writeheader()
        for sample in samples:
            writer.writerow(
                {
                    "seconds": _round_seconds(sample.seconds),
                    "rawScore": round(sample.raw_score, 6),
                    "smoothedScore": round(sample.smoothed_score, 6),
                }
            )
    (directory / "motion_scores.json").write_text(
        json.dumps([asdict(sample) for sample in samples], indent=2), encoding="utf-8"
    )
    (directory / "analysis.json").write_text(
        json.dumps(result, indent=2), encoding="utf-8"
    )


def _opencv_motion_samples(
    path: Path, config: DetectorConfig
) -> tuple[list[tuple[float, float]], int, float]:
    capture = cv2.VideoCapture(str(path))
    if not capture.isOpened():
        capture.release()
        raise SwingDetectionError(f"Video could not be opened: {path}")

    source_fps = float(capture.get(cv2.CAP_PROP_FPS))
    if not math.isfinite(source_fps) or source_fps <= 0:
        capture.release()
        raise SwingDetectionError(f"Video has an invalid frame rate: {path}")

    source_frame_index = 0
    next_sample_seconds = 0.0
    decoded_frames = 0

    def frames() -> Iterator[tuple[float, np.ndarray]]:
        nonlocal source_frame_index, next_sample_seconds, decoded_frames
        while True:
            ok, frame = capture.read()
            if not ok:
                break
            decoded_frames += 1
            frame_seconds = source_frame_index / source_fps
            source_frame_index += 1
            if frame_seconds + (0.5 / source_fps) < next_sample_seconds:
                continue
            yield frame_seconds, _prepare_frame(frame, config)
            next_sample_seconds += 1.0 / config.analysis_fps

    try:
        raw_samples, analyzed_frames = _motion_samples(frames(), config)
    finally:
        capture.release()

    if decoded_frames == 0:
        raise SwingDetectionError(f"Video contains no decodable frames: {path}")
    return raw_samples, analyzed_frames, decoded_frames / source_fps


def analyze_video(
    video_path: str | Path,
    config: DetectorConfig | None = None,
    debug_output_dir: str | Path | None = None,
) -> dict[str, Any]:
    """Analyze an existing video without modifying it and return JSON-safe data."""

    started = time.perf_counter()
    config = config or DetectorConfig()
    path = Path(video_path)
    if not path.is_file():
        raise SwingDetectionError(f"Video does not exist or is not a file: {path}")

    if config.backend == "ffmpeg":
        metadata = _probe_video(path, config)
        raw_samples, analyzed_frames = _ffmpeg_motion_samples(path, config, metadata)
        source_duration = metadata.duration_seconds
    else:
        raw_samples, analyzed_frames, source_duration = _opencv_motion_samples(
            path, config
        )

    samples = _smooth_scores(raw_samples, config)
    elapsed = time.perf_counter() - started
    result: dict[str, Any] = {
        "candidates": extract_candidates(samples, config),
        "backend": config.backend,
        "sourceDurationSeconds": _round_seconds(source_duration),
        "analysisDurationSeconds": round(elapsed, 4),
        "analyzedVideoDurationSeconds": _round_seconds(source_duration),
        "framesAnalyzed": analyzed_frames,
        "processingRatio": round(elapsed / source_duration, 4),
    }
    if debug_output_dir is not None:
        _write_debug_output(Path(debug_output_dir), samples, result)
    return result
