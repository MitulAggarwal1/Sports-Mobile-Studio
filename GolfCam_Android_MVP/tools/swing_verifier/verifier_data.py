"""Manifest integrity and candidate-level sequence loading for Swing Verifier."""

from __future__ import annotations

import json
import hashlib
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable

from PIL import Image
from torch.utils.data import Dataset


EXPECTED_FRAME_NAMES = [f"frame_{index:03d}.jpg" for index in range(10)]
LABEL_TO_TARGET = {
    "REAL_SWING": "SWING",
    "PRACTICE_SWING": "SWING",
    "NOT_A_SWING": "NOT_SWING",
}


class IntegrityError(ValueError):
    """Raised when the authoritative manifest or its image data is invalid."""


@dataclass(frozen=True)
class CandidateSequence:
    split: str
    sample: dict[str, Any]
    frame_paths: tuple[Path, ...]

    @property
    def target_index(self) -> int:
        return 1 if self.sample["binaryTarget"] == "SWING" else 0


def read_manifest(path: Path) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def candidate_sequences(
    manifest: dict[str, Any], dataset_root: Path
) -> dict[str, list[CandidateSequence]]:
    return {
        split: [
            CandidateSequence(
                split=split,
                sample=sample,
                frame_paths=tuple(dataset_root / relative for relative in sample.get("frameFiles", [])),
            )
            for sample in manifest.get(split, [])
        ]
        for split in ("train", "validation")
    }


def audit_manifest(
    manifest: dict[str, Any], dataset_root: Path, verify_images: bool = True, strict: bool = True
) -> tuple[dict[str, Any], dict[str, list[CandidateSequence]]]:
    sequences = candidate_sequences(manifest, dataset_root)
    all_sequences = sequences["train"] + sequences["validation"]
    ids = [sequence.sample.get("candidateId") for sequence in all_sequences]
    duplicate_ids = sorted(candidate_id for candidate_id, count in Counter(ids).items() if count > 1)
    train_groups = {sequence.sample.get("captureGroupId") for sequence in sequences["train"]}
    validation_groups = {
        sequence.sample.get("captureGroupId") for sequence in sequences["validation"]
    }
    leaking_groups = sorted(str(group) for group in train_groups & validation_groups)
    missing_frames: list[str] = []
    corrupt_images: list[dict[str, str]] = []
    frame_count_errors: list[dict[str, Any]] = []
    frame_order_errors: list[dict[str, Any]] = []
    mapping_errors: list[dict[str, Any]] = []
    frame_hash_splits: dict[str, set[str]] = defaultdict(set)
    candidate_hash_splits: dict[str, set[str]] = defaultdict(set)

    for sequence in all_sequences:
        sample = sequence.sample
        candidate_id = str(sample.get("candidateId"))
        if len(sequence.frame_paths) != 10:
            frame_count_errors.append({"candidateId": candidate_id, "count": len(sequence.frame_paths)})
        names = [path.name for path in sequence.frame_paths]
        if names != EXPECTED_FRAME_NAMES:
            frame_order_errors.append({"candidateId": candidate_id, "names": names})
        expected_target = LABEL_TO_TARGET.get(sample.get("humanLabel"))
        if expected_target != sample.get("binaryTarget"):
            mapping_errors.append(
                {
                    "candidateId": candidate_id,
                    "humanLabel": sample.get("humanLabel"),
                    "binaryTarget": sample.get("binaryTarget"),
                    "expectedTarget": expected_target,
                }
            )
        sequence_hashes: list[str] = []
        for frame_path in sequence.frame_paths:
            if not frame_path.is_file():
                missing_frames.append(str(frame_path))
                continue
            frame_hash = hashlib.sha256(frame_path.read_bytes()).hexdigest()
            sequence_hashes.append(frame_hash)
            frame_hash_splits[frame_hash].add(sequence.split)
            if verify_images:
                try:
                    with Image.open(frame_path) as image:
                        image.verify()
                except Exception as error:  # Pillow exposes several decoder-specific errors.
                    corrupt_images.append(
                        {"path": str(frame_path), "error": f"{type(error).__name__}: {error}"}
                    )
        if len(sequence_hashes) == len(sequence.frame_paths) == 10:
            candidate_hash = hashlib.sha256("|".join(sequence_hashes).encode()).hexdigest()
            candidate_hash_splits[candidate_hash].add(sequence.split)

    issues = {
        "duplicateCandidateIds": duplicate_ids,
        "leakingCaptureGroupIds": leaking_groups,
        "frameCountErrors": frame_count_errors,
        "frameOrderErrors": frame_order_errors,
        "mappingErrors": mapping_errors,
        "missingFrames": missing_frames,
        "corruptImages": corrupt_images,
    }
    report = {
        "status": "pass" if not any(issues.values()) else "fail",
        "datasetRoot": str(dataset_root.resolve()),
        "totalCandidates": len(all_sequences),
        "totalFramesExpected": len(all_sequences) * 10,
        "candidateIdsUnique": not duplicate_ids,
        "captureGroupsDisjoint": not leaking_groups,
        "identicalFrameHashesAcrossSplits": sum(
            splits == {"train", "validation"} for splits in frame_hash_splits.values()
        ),
        "identicalCandidateSequencesAcrossSplits": sum(
            splits == {"train", "validation"} for splits in candidate_hash_splits.values()
        ),
        "train": split_summary(sequences["train"]),
        "validation": split_summary(sequences["validation"]),
        **issues,
    }
    if strict and report["status"] != "pass":
        failed = [name for name, values in issues.items() if values]
        raise IntegrityError("Dataset integrity failed: " + ", ".join(failed))
    return report, sequences


def split_summary(sequences: list[CandidateSequence]) -> dict[str, Any]:
    return {
        "candidateCount": len(sequences),
        "captureGroupCount": len({item.sample["captureGroupId"] for item in sequences}),
        "classCounts": dict(sorted(Counter(
            item.sample["binaryTarget"] for item in sequences
        ).items())),
        "humanLabelCounts": dict(sorted(Counter(
            item.sample["humanLabel"] for item in sequences
        ).items())),
    }


class CandidateSequenceDataset(Dataset):
    """Returns one ordered ten-frame tensor and one label per candidate."""

    def __init__(
        self,
        sequences: list[CandidateSequence],
        transform: Callable[[Image.Image], Any],
    ) -> None:
        self.sequences = sequences
        self.transform = transform

    def __len__(self) -> int:
        return len(self.sequences)

    def __getitem__(self, index: int):
        import torch

        sequence = self.sequences[index]
        ordered_frames = []
        for path in sequence.frame_paths:
            with Image.open(path) as image:
                ordered_frames.append(self.transform(image.convert("RGB")))
        return torch.stack(ordered_frames), sequence.target_index, sequence.sample
