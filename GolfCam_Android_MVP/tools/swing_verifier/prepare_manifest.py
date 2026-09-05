#!/usr/bin/env python3
"""Prepare capture-group-safe train/validation manifests for Swing Verifier v1."""

from __future__ import annotations

import argparse
import hashlib
import json
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any


def grouped_split(
    samples: list[dict[str, Any]], validation_fraction: float = 0.2, seed: str = "golfcam-v1"
) -> dict[str, list[dict[str, Any]]]:
    if not 0.0 < validation_fraction < 1.0:
        raise ValueError("validation_fraction must be between zero and one")
    groups: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for sample in samples:
        group_id = sample.get("captureGroupId")
        if not group_id:
            raise ValueError("Every sample must have captureGroupId")
        groups[str(group_id)].append(sample)
    ordered_groups = sorted(
        groups,
        key=lambda value: hashlib.sha256(f"{seed}|{value}".encode()).hexdigest(),
    )
    if len(ordered_groups) < 2:
        validation_groups: set[str] = set()
    else:
        count = max(1, min(len(ordered_groups) - 1, round(len(ordered_groups) * validation_fraction)))
        validation_groups = set(ordered_groups[:count])
    return {
        "train": [sample for group in ordered_groups if group not in validation_groups for sample in groups[group]],
        "validation": [sample for group in ordered_groups if group in validation_groups for sample in groups[group]],
    }


def prepare_manifest(metadata: dict[str, Any], validation_fraction: float = 0.2) -> dict[str, Any]:
    eligible = [
        sample for sample in metadata.get("samples", [])
        if sample.get("includedInBinaryV1") and sample.get("binaryTarget") in {"SWING", "NOT_SWING"}
    ]
    split = grouped_split(eligible, validation_fraction)
    all_groups = {sample["captureGroupId"] for sample in eligible}
    return {
        "schemaVersion": 1,
        "sourceSchemaVersion": metadata.get("schemaVersion"),
        "splitUnit": "captureGroupId",
        "classCounts": dict(Counter(sample["binaryTarget"] for sample in eligible)),
        "sourceCaptureCount": len(all_groups),
        "trainCaptureCount": len({sample["captureGroupId"] for sample in split["train"]}),
        "validationCaptureCount": len({sample["captureGroupId"] for sample in split["validation"]}),
        "train": split["train"],
        "validation": split["validation"],
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("metadata", type=Path, help="Exported swing-verifier-dataset/metadata.json")
    parser.add_argument("--output", type=Path, default=Path("training-manifest.json"))
    parser.add_argument("--validation-fraction", type=float, default=0.2)
    args = parser.parse_args()
    metadata = json.loads(args.metadata.read_text(encoding="utf-8"))
    manifest = prepare_manifest(metadata, args.validation_fraction)
    args.output.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: manifest[key] for key in (
        "classCounts", "sourceCaptureCount", "trainCaptureCount", "validationCaptureCount"
    )}, indent=2))


if __name__ == "__main__":
    main()
