import tempfile
import unittest
from pathlib import Path

import numpy as np
import torch
from PIL import Image

from verifier_data import (
    CandidateSequenceDataset,
    IntegrityError,
    audit_manifest,
    candidate_sequences,
)
from verifier_metrics import binary_metrics, threshold_analysis
from verifier_model import aggregate_candidate_features


class SwingVerifierV1Test(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)

    def tearDown(self):
        self.temporary.cleanup()

    def sample(self, candidate_id="candidate-a", group="group-a", label="REAL_SWING"):
        target = "SWING" if label in {"REAL_SWING", "PRACTICE_SWING"} else "NOT_SWING"
        directory = self.root / target.lower() / candidate_id
        directory.mkdir(parents=True)
        frame_files = []
        for index in range(10):
            path = directory / f"frame_{index:03d}.jpg"
            Image.new("RGB", (4, 4), (index, 0, 0)).save(path, format="PNG")
            frame_files.append(str(path.relative_to(self.root)).replace("\\", "/"))
        return {
            "candidateId": candidate_id,
            "captureGroupId": group,
            "humanLabel": label,
            "binaryTarget": target,
            "motionScore": 0.5,
            "frameFiles": frame_files,
        }

    def test_candidate_sequence_loading_preserves_ten_frame_order(self):
        sample = self.sample()
        manifest = {"train": [sample], "validation": []}
        sequences = candidate_sequences(manifest, self.root)["train"]
        dataset = CandidateSequenceDataset(
            sequences,
            lambda image: torch.from_numpy(np.asarray(image).copy()).permute(2, 0, 1),
        )

        frames, target, metadata = dataset[0]

        self.assertEqual((10, 3, 4, 4), tuple(frames.shape))
        self.assertEqual(list(range(10)), frames[:, 0, 0, 0].tolist())
        self.assertEqual(1, target)
        self.assertEqual("candidate-a", metadata["candidateId"])

    def test_capture_group_leakage_is_rejected(self):
        manifest = {
            "train": [self.sample("train", "shared")],
            "validation": [self.sample("validation", "shared", "NOT_A_SWING")],
        }
        with self.assertRaisesRegex(IntegrityError, "leakingCaptureGroupIds"):
            audit_manifest(manifest, self.root)

    def test_missing_frame_is_rejected(self):
        sample = self.sample()
        (self.root / sample["frameFiles"][3]).unlink()
        with self.assertRaisesRegex(IntegrityError, "missingFrames"):
            audit_manifest({"train": [sample], "validation": []}, self.root)

    def test_class_mapping_is_enforced(self):
        sample = self.sample(label="PRACTICE_SWING")
        sample["binaryTarget"] = "NOT_SWING"
        with self.assertRaisesRegex(IntegrityError, "mappingErrors"):
            audit_manifest({"train": [sample], "validation": []}, self.root)

    def test_candidate_level_mean_and_mean_max_aggregation(self):
        features = torch.tensor([[[1.0, 4.0], [3.0, 2.0]]])
        self.assertTrue(torch.equal(
            torch.tensor([[2.0, 3.0]]),
            aggregate_candidate_features(features, "mean"),
        ))
        self.assertTrue(torch.equal(
            torch.tensor([[2.0, 3.0, 3.0, 4.0]]),
            aggregate_candidate_features(features, "mean_max"),
        ))

    def test_metrics_and_threshold_analysis_are_candidate_level(self):
        targets = [1, 1, 0, 0]
        probabilities = [0.9, 0.4, 0.6, 0.1]
        metrics = binary_metrics(targets, probabilities, 0.5)
        rows = threshold_analysis(targets, probabilities, (0.4, 0.5))
        self.assertEqual({"tp": 1, "fp": 1, "tn": 1, "fn": 1}, metrics["confusionMatrix"])
        self.assertEqual(2, len(rows))
        self.assertEqual(1.0, rows[0]["swingRecall"])

    def test_manifest_audit_is_deterministic(self):
        manifest = {
            "train": [self.sample("a", "one")],
            "validation": [self.sample("b", "two", "NOT_A_SWING")],
        }
        first, _ = audit_manifest(manifest, self.root)
        second, _ = audit_manifest(manifest, self.root)
        self.assertEqual(first, second)
        self.assertTrue(first["candidateIdsUnique"])
        self.assertTrue(first["captureGroupsDisjoint"])


if __name__ == "__main__":
    unittest.main()
