"""Command-line interface for post-recording swing detection."""

from __future__ import annotations

import argparse
import json
import sys

from .detector import (
    DetectorConfig,
    RegionOfInterest,
    SwingDetectionError,
    analyze_video,
)


def _roi(value: str) -> RegionOfInterest:
    try:
        coordinates = [float(item) for item in value.split(",")]
        if len(coordinates) != 4:
            raise ValueError
        return RegionOfInterest(*coordinates)
    except ValueError as exc:
        raise argparse.ArgumentTypeError(
            "ROI must be x,y,width,height in normalized coordinates"
        ) from exc


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Detect likely golf swings in a completed video"
    )
    parser.add_argument("video")
    parser.add_argument("--backend", choices=("ffmpeg", "opencv"), default="ffmpeg")
    parser.add_argument("--width", type=int, default=320)
    parser.add_argument("--fps", type=float, default=10.0)
    parser.add_argument("--roi", type=_roi, default=RegionOfInterest())
    parser.add_argument("--motion-threshold", type=float, default=0.015)
    parser.add_argument("--pixel-threshold", type=int, default=20)
    parser.add_argument("--smoothing-seconds", type=float, default=0.3)
    parser.add_argument("--min-seconds", type=float, default=0.5)
    parser.add_argument("--max-seconds", type=float, default=5.0)
    parser.add_argument("--merge-gap-seconds", type=float, default=0.5)
    parser.add_argument("--score-saturation", type=float, default=0.12)
    parser.add_argument("--ffmpeg-timeout-seconds", type=float)
    parser.add_argument("--debug-output-dir")
    args = parser.parse_args()
    try:
        config = DetectorConfig(
            backend=args.backend,
            analysis_width=args.width,
            analysis_fps=args.fps,
            pixel_difference_threshold=args.pixel_threshold,
            smoothing_seconds=args.smoothing_seconds,
            motion_threshold=args.motion_threshold,
            min_region_seconds=args.min_seconds,
            max_region_seconds=args.max_seconds,
            merge_gap_seconds=args.merge_gap_seconds,
            score_saturation=args.score_saturation,
            roi=args.roi,
            ffmpeg_timeout_seconds=args.ffmpeg_timeout_seconds,
        )
        result = analyze_video(args.video, config, args.debug_output_dir)
    except (SwingDetectionError, ValueError) as exc:
        print(json.dumps({"error": str(exc)}, separators=(",", ":")))
        return 2
    print(json.dumps(result, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
