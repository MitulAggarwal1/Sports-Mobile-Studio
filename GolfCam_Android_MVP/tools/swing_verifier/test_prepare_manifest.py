import unittest

from evaluate import evaluate
from prepare_manifest import grouped_split, prepare_manifest


class ManifestTest(unittest.TestCase):
    def test_grouped_split_never_leaks_capture(self):
        samples = [
            {"candidateId": f"{group}-{index}", "captureGroupId": group, "binaryTarget": "SWING"}
            for group in ("a", "b", "c", "d") for index in range(3)
        ]
        split = grouped_split(samples, 0.25)
        train = {sample["captureGroupId"] for sample in split["train"]}
        validation = {sample["captureGroupId"] for sample in split["validation"]}
        self.assertFalse(train & validation)

    def test_manifest_excludes_non_binary_samples(self):
        metadata = {"schemaVersion": 1, "samples": [
            {"candidateId": "a", "captureGroupId": "one", "binaryTarget": "SWING", "includedInBinaryV1": True},
            {"candidateId": "b", "captureGroupId": "two", "binaryTarget": None, "includedInBinaryV1": False},
        ]}
        manifest = prepare_manifest(metadata)
        self.assertEqual(1, len(manifest["train"]) + len(manifest["validation"]))
        self.assertEqual({"SWING": 1}, manifest["classCounts"])

    def test_evaluation_reports_metrics_and_subtypes(self):
        samples = [
            {"candidateId": "s", "binaryTarget": "SWING"},
            {"candidateId": "n", "binaryTarget": "NOT_SWING", "notSwingSubtype": "WAGGLE"},
        ]
        report = evaluate(samples, {"s": "SWING", "n": "SWING"})
        self.assertEqual({"tp": 1, "fp": 1, "tn": 0, "fn": 0}, report["confusionMatrix"])
        self.assertEqual({"WAGGLE": 1}, report["notSwingFalsePositivesBySubtype"])


if __name__ == "__main__":
    unittest.main()
