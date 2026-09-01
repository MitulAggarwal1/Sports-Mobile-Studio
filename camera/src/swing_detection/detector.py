"""Lightweight post-recording swing detection based on frame differences."""

from __future__ import annotations

import csv
import json
import math
import time
from collections import deque
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any, Sequence

import cv2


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

    def __post_init__(self) -> None:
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


@dataclass(frozen=True)
class MotionSample:
    seconds: float
    raw_score: float
    smoothed_score: float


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

    capture = cv2.VideoCapture(str(path))
    if not capture.isOpened():
        capture.release()
        raise SwingDetectionError(f"Video could not be opened: {path}")

    source_fps = float(capture.get(cv2.CAP_PROP_FPS))
    if not math.isfinite(source_fps) or source_fps <= 0:
        capture.release()
        raise SwingDetectionError(f"Video has an invalid frame rate: {path}")

    raw_samples: list[tuple[float, float]] = []
    previous = None
    source_frame_index = 0
    next_sample_seconds = 0.0
    decoded_frames = 0
    try:
        while True:
            ok, frame = capture.read()
            if not ok:
                break
            decoded_frames += 1
            frame_seconds = source_frame_index / source_fps
            source_frame_index += 1
            if frame_seconds + (0.5 / source_fps) < next_sample_seconds:
                continue
            prepared = _prepare_frame(frame, config)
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
            next_sample_seconds += 1.0 / config.analysis_fps
    finally:
        capture.release()

    if decoded_frames == 0:
        raise SwingDetectionError(f"Video contains no decodable frames: {path}")

    samples = _smooth_scores(raw_samples, config)
    elapsed = time.perf_counter() - started
    result: dict[str, Any] = {
        "candidates": extract_candidates(samples, config),
        "analysisDurationSeconds": round(elapsed, 4),
        "analyzedVideoDurationSeconds": _round_seconds(decoded_frames / source_fps),
        "framesAnalyzed": len(samples) + (1 if previous is not None else 0),
    }
    if debug_output_dir is not None:
        _write_debug_output(Path(debug_output_dir), samples, result)
    return result
