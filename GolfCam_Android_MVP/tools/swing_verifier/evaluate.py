#!/usr/bin/env python3
"""Evaluation helpers for future SWING vs NOT_SWING verifier predictions."""

from __future__ import annotations

from collections import Counter
from typing import Any


def evaluate(samples: list[dict[str, Any]], predictions: dict[str, str]) -> dict[str, Any]:
    pairs = [
        (sample, predictions[sample["candidateId"]])
        for sample in samples
        if sample["candidateId"] in predictions
    ]
    tp = sum(sample["binaryTarget"] == "SWING" and prediction == "SWING" for sample, prediction in pairs)
    fp = sum(sample["binaryTarget"] == "NOT_SWING" and prediction == "SWING" for sample, prediction in pairs)
    tn = sum(sample["binaryTarget"] == "NOT_SWING" and prediction == "NOT_SWING" for sample, prediction in pairs)
    fn = sum(sample["binaryTarget"] == "SWING" and prediction == "NOT_SWING" for sample, prediction in pairs)
    precision = tp / (tp + fp) if tp + fp else 0.0
    recall = tp / (tp + fn) if tp + fn else 0.0
    false_positive_subtypes = Counter(
        sample.get("notSwingSubtype") or "UNSPECIFIED"
        for sample, prediction in pairs
        if sample["binaryTarget"] == "NOT_SWING" and prediction == "SWING"
    )
    return {
        "precision": precision,
        "recall": recall,
        "f1": 2 * precision * recall / (precision + recall) if precision + recall else 0.0,
        "confusionMatrix": {"tp": tp, "fp": fp, "tn": tn, "fn": fn},
        "falsePositives": fp,
        "falseNegatives": fn,
        "notSwingFalsePositivesBySubtype": dict(false_positive_subtypes),
    }
