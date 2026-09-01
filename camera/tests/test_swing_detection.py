import hashlib
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import cv2
import numpy as np


CAMERA_DIRECTORY = Path(__file__).resolve().parents[1]
SOURCE_DIRECTORY = CAMERA_DIRECTORY / "src"
sys.path.insert(0, str(SOURCE_DIRECTORY))

from swing_detection import (  # noqa: E402
    DetectorConfig,
    MotionSample,
    RegionOfInterest,
    SwingDetectionError,
    analyze_video,
    extract_candidates,
)


def samples(active_ranges, count=80, fps=10.0, active_score=0.08):
    active_indexes = {
        index for start, end in active_ranges for index in range(start, end + 1)
    }
    return [
        MotionSample(
            index / fps,
            active_score if index in active_indexes else 0.0,
            active_score if index in active_indexes else 0.0,
        )
        for index in range(count)
    ]


class CandidateExtractionTests(unittest.TestCase):
    def setUp(self):
        self.config = DetectorConfig(
            analysis_fps=10.0,
            smoothing_seconds=0,
            min_region_seconds=0.5,
            max_region_seconds=4.0,
            merge_gap_seconds=0.5,
        )

    def test_no_movement_has_zero_candidates(self):
        self.assertEqual(extract_candidates(samples([]), self.config), [])

    def test_one_clear_movement_burst_has_one_candidate(self):
        result = extract_candidates(samples([(20, 31)]), self.config)

        self.assertEqual(len(result), 1)
        self.assertEqual(result[0]["startSeconds"], 2.0)
        self.assertEqual(result[0]["endSeconds"], 3.1)
        self.assertEqual(result[0]["peakMotionSeconds"], 2.0)

    def test_two_separated_bursts_have_two_candidates(self):
        result = extract_candidates(samples([(10, 19), (40, 51)]), self.config)

        self.assertEqual(len(result), 2)

    def test_short_noise_is_rejected(self):
        result = extract_candidates(samples([(20, 21)]), self.config)

        self.assertEqual(result, [])

    def test_nearby_regions_are_merged(self):
        result = extract_candidates(samples([(10, 15), (19, 25)]), self.config)

        self.assertEqual(len(result), 1)
        self.assertEqual(result[0]["startSeconds"], 1.0)
        self.assertEqual(result[0]["endSeconds"], 2.5)

    def test_fixed_sequence_is_deterministic(self):
        fixed = samples([(10, 20), (40, 50)])

        first = extract_candidates(fixed, self.config)
        second = extract_candidates(fixed, self.config)

        self.assertEqual(first, second)
        self.assertEqual(
            json.dumps(first, sort_keys=True),
            json.dumps(second, sort_keys=True),
        )


class VideoAnalysisTests(unittest.TestCase):
    def setUp(self):
        self.temporary_directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary_directory.cleanup)
        self.directory = Path(self.temporary_directory.name)

    def write_video(self, name="test.mp4"):
        path = self.directory / name
        writer = cv2.VideoWriter(
            str(path),
            cv2.VideoWriter_fourcc(*"mp4v"),
            10.0,
            (96, 64),
        )
        if not writer.isOpened():
            self.skipTest("OpenCV MP4 writer is unavailable")
        for index in range(40):
            frame = np.zeros((64, 96, 3), dtype=np.uint8)
            if 10 <= index <= 23:
                x = 58 + (index - 10)
                cv2.rectangle(frame, (x, 18), (x + 20, 48), (255, 255, 255), -1)
            writer.write(frame)
        writer.release()
        return path

    def detector_config(self, roi=RegionOfInterest()):
        return DetectorConfig(
            analysis_width=96,
            analysis_fps=10.0,
            smoothing_seconds=0,
            pixel_difference_threshold=10,
            motion_threshold=0.01,
            min_region_seconds=0.5,
            max_region_seconds=4.0,
            roi=roi,
        )

    def test_configurable_roi_excludes_movement(self):
        video = self.write_video()

        full_frame = analyze_video(video, self.detector_config())
        left_half = analyze_video(
            video,
            self.detector_config(RegionOfInterest(0, 0, 0.5, 1)),
        )

        self.assertEqual(len(full_frame["candidates"]), 1)
        self.assertEqual(left_half["candidates"], [])

    def test_malformed_video_fails_cleanly(self):
        bad_video = self.directory / "bad.mp4"
        bad_video.write_bytes(b"not an mp4")

        with self.assertRaisesRegex(SwingDetectionError, "could not be opened"):
            analyze_video(bad_video)

    def test_source_video_is_never_modified(self):
        video = self.write_video()
        before_stat = video.stat()
        before_hash = hashlib.sha256(video.read_bytes()).hexdigest()

        analyze_video(video, self.detector_config())

        after_stat = video.stat()
        after_hash = hashlib.sha256(video.read_bytes()).hexdigest()
        self.assertEqual(before_hash, after_hash)
        self.assertEqual(before_stat.st_size, after_stat.st_size)
        self.assertEqual(before_stat.st_mtime_ns, after_stat.st_mtime_ns)

    def test_optional_debug_output_contains_scores_candidates_and_timing(self):
        video = self.write_video()
        debug_directory = self.directory / "debug"

        result = analyze_video(video, self.detector_config(), debug_directory)

        self.assertTrue((debug_directory / "motion_scores.csv").is_file())
        self.assertTrue((debug_directory / "motion_scores.json").is_file())
        saved = json.loads(
            (debug_directory / "analysis.json").read_text(encoding="utf-8")
        )
        self.assertEqual(saved["candidates"], result["candidates"])
        self.assertIn("analysisDurationSeconds", saved)

    def test_cli_prints_json_only(self):
        video = self.write_video()
        environment = os.environ.copy()
        environment["PYTHONPATH"] = str(SOURCE_DIRECTORY)

        completed = subprocess.run(
            [sys.executable, "-m", "swing_detection", str(video), "--width", "96"],
            check=True,
            capture_output=True,
            text=True,
            env=environment,
        )

        self.assertIsInstance(json.loads(completed.stdout), dict)
        self.assertEqual(completed.stderr, "")


if __name__ == "__main__":
    unittest.main()
