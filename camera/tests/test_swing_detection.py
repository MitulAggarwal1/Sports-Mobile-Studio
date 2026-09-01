import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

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
import swing_detection.detector as detector_module  # noqa: E402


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
            backend="opencv",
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
            analyze_video(bad_video, DetectorConfig(backend="opencv"))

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


class FFmpegBackendTests(unittest.TestCase):
    def setUp(self):
        if not shutil.which("ffmpeg") or not shutil.which("ffprobe"):
            self.skipTest("FFmpeg and FFprobe are required for backend tests")
        self.temporary_directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary_directory.cleanup)
        self.directory = Path(self.temporary_directory.name)

    def write_video(self, name="test with spaces.mp4"):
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

    def config(self, backend="ffmpeg"):
        return DetectorConfig(
            backend=backend,
            analysis_width=96,
            analysis_fps=10.0,
            smoothing_seconds=0,
            pixel_difference_threshold=10,
            motion_threshold=0.01,
            min_region_seconds=0.5,
            max_region_seconds=4.0,
        )

    def test_ffmpeg_backend_yields_expected_candidate_and_source_timestamps(self):
        result = analyze_video(self.write_video(), self.config())

        self.assertEqual(result["backend"], "ffmpeg")
        self.assertEqual(len(result["candidates"]), 1)
        candidate = result["candidates"][0]
        self.assertAlmostEqual(candidate["startSeconds"], 1.0, delta=0.1)
        self.assertAlmostEqual(candidate["endSeconds"], 2.4, delta=0.1)
        self.assertEqual(result["framesAnalyzed"], 40)
        self.assertAlmostEqual(result["sourceDurationSeconds"], 4.0, delta=0.1)
        self.assertGreaterEqual(result["processingRatio"], 0)

    def test_opencv_and_ffmpeg_candidates_agree_within_one_sample(self):
        video = self.write_video()

        ffmpeg_result = analyze_video(video, self.config("ffmpeg"))
        opencv_result = analyze_video(video, self.config("opencv"))

        self.assertEqual(
            len(ffmpeg_result["candidates"]), len(opencv_result["candidates"])
        )
        for ffmpeg_candidate, opencv_candidate in zip(
            ffmpeg_result["candidates"], opencv_result["candidates"]
        ):
            for field in ("startSeconds", "endSeconds", "peakMotionSeconds"):
                self.assertAlmostEqual(
                    ffmpeg_candidate[field], opencv_candidate[field], delta=0.1
                )

    def test_ffmpeg_command_receives_configured_fps_width_and_safe_path(self):
        path = Path("directory with spaces/video name.mp4")
        config = DetectorConfig(analysis_width=222, analysis_fps=7.5)

        command = detector_module._build_ffmpeg_command(path, config, 222, 124)
        filters = command[command.index("-vf") + 1]

        self.assertIn("fps=7.5", filters)
        self.assertIn("scale=222:124", filters)
        self.assertIn(str(path), command)
        self.assertFalse(any('"' in argument for argument in command))

    def test_ffmpeg_grayscale_frames_skip_resize_and_color_conversion(self):
        video = self.write_video()

        with (
            mock.patch.object(
                detector_module.cv2,
                "resize",
                side_effect=AssertionError("unexpected resize"),
            ),
            mock.patch.object(
                detector_module.cv2,
                "cvtColor",
                side_effect=AssertionError("unexpected color conversion"),
            ),
        ):
            result = analyze_video(video, self.config())

        self.assertEqual(len(result["candidates"]), 1)

    def test_ffmpeg_source_video_with_spaces_is_untouched(self):
        video = self.write_video()
        before_stat = video.stat()
        before_hash = hashlib.sha256(video.read_bytes()).hexdigest()

        analyze_video(video, self.config())

        after_stat = video.stat()
        self.assertEqual(hashlib.sha256(video.read_bytes()).hexdigest(), before_hash)
        self.assertEqual(after_stat.st_size, before_stat.st_size)
        self.assertEqual(after_stat.st_mtime_ns, before_stat.st_mtime_ns)

    def test_missing_ffmpeg_fails_without_silent_fallback(self):
        video = self.write_video()
        config = DetectorConfig(
            backend="ffmpeg",
            ffmpeg_executable="definitely-not-a-real-ffmpeg",
        )

        with self.assertRaisesRegex(SwingDetectionError, "FFmpeg executable"):
            analyze_video(video, config)

    def test_ffmpeg_nonzero_exit_fails_cleanly(self):
        video = self.write_video()
        process = mock.Mock()
        process.stdout = io.BytesIO()
        process.wait.return_value = 7
        metadata = detector_module.VideoMetadata(4, 2, 1.0)
        config = DetectorConfig(analysis_width=4, blur_kernel_size=1)

        def failed_process(*args, **kwargs):
            kwargs["stderr"].write(b"decoder failed")
            return process

        with mock.patch.object(
            detector_module.subprocess, "Popen", side_effect=failed_process
        ):
            with self.assertRaisesRegex(SwingDetectionError, "decoder failed"):
                detector_module._ffmpeg_motion_samples(video, config, metadata)

    def test_partial_raw_frame_fails_and_process_is_cleaned_up(self):
        video = self.write_video()
        process = mock.Mock()
        process.stdout = io.BytesIO(b"\x00" * 10)
        process.poll.return_value = None
        process.wait.return_value = 0
        metadata = detector_module.VideoMetadata(4, 2, 1.0)
        config = DetectorConfig(analysis_width=4, blur_kernel_size=1)

        with mock.patch.object(
            detector_module.subprocess, "Popen", return_value=process
        ):
            with self.assertRaisesRegex(SwingDetectionError, "partial raw frame"):
                detector_module._ffmpeg_motion_samples(video, config, metadata)

        process.terminate.assert_called_once()
        process.wait.assert_called()

    def test_process_cleanup_occurs_when_frame_processing_raises(self):
        video = self.write_video()
        process = mock.Mock()
        process.stdout = io.BytesIO(b"\x00" * 16)
        process.poll.return_value = None
        process.wait.return_value = 0
        metadata = detector_module.VideoMetadata(4, 2, 1.0)
        config = DetectorConfig(analysis_width=4, blur_kernel_size=1)

        with (
            mock.patch.object(
                detector_module.subprocess, "Popen", return_value=process
            ),
            mock.patch.object(
                detector_module,
                "_prepare_gray_frame",
                side_effect=RuntimeError("processing failed"),
            ),
        ):
            with self.assertRaisesRegex(RuntimeError, "processing failed"):
                detector_module._ffmpeg_motion_samples(video, config, metadata)

        process.terminate.assert_called_once()
        process.wait.assert_called()


if __name__ == "__main__":
    unittest.main()
