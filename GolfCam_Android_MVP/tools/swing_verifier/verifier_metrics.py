"""Candidate-level binary metrics and threshold analysis."""

from __future__ import annotations

from typing import Iterable


def binary_metrics(targets: Iterable[int], probabilities: Iterable[float], threshold: float) -> dict:
    target_list = list(targets)
    probability_list = list(probabilities)
    predictions = [int(value >= threshold) for value in probability_list]
    tp = sum(target == 1 and prediction == 1 for target, prediction in zip(target_list, predictions))
    fp = sum(target == 0 and prediction == 1 for target, prediction in zip(target_list, predictions))
    tn = sum(target == 0 and prediction == 0 for target, prediction in zip(target_list, predictions))
    fn = sum(target == 1 and prediction == 0 for target, prediction in zip(target_list, predictions))
    precision = safe_ratio(tp, tp + fp)
    recall = safe_ratio(tp, tp + fn)
    return {
        "threshold": threshold,
        "accuracy": safe_ratio(tp + tn, len(target_list)),
        "swingPrecision": precision,
        "swingRecall": recall,
        "notSwingRecall": safe_ratio(tn, tn + fp),
        "f1": safe_ratio(2 * precision * recall, precision + recall),
        "confusionMatrix": {"tp": tp, "fp": fp, "tn": tn, "fn": fn},
    }


def threshold_analysis(
    targets: Iterable[int], probabilities: Iterable[float], thresholds=(0.3, 0.4, 0.5, 0.6, 0.7)
) -> list[dict]:
    target_list = list(targets)
    probability_list = list(probabilities)
    return [binary_metrics(target_list, probability_list, threshold) for threshold in thresholds]


def safe_ratio(numerator: float, denominator: float) -> float:
    return float(numerator / denominator) if denominator else 0.0

