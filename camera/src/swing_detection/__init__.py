"""Post-recording golf-swing motion detection."""

from .detector import (
    DetectorConfig,
    MotionSample,
    RegionOfInterest,
    SwingDetectionError,
    analyze_video,
    extract_candidates,
)

__all__ = [
    "DetectorConfig",
    "MotionSample",
    "RegionOfInterest",
    "SwingDetectionError",
    "analyze_video",
    "extract_candidates",
]
