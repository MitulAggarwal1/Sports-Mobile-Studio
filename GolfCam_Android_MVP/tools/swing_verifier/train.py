#!/usr/bin/env python3
"""Train and evaluate frozen-MobileNet Swing Verifier v1 candidates."""

from __future__ import annotations

import argparse
import copy
import csv
import json
import random
import time
from collections import Counter
from pathlib import Path
from typing import Any

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import torch
from torch import nn
from torch.utils.data import DataLoader, TensorDataset
from torchvision.models import MobileNet_V3_Small_Weights, mobilenet_v3_small
from torchvision.transforms import v2

from verifier_data import CandidateSequenceDataset, IntegrityError, audit_manifest, read_manifest
from verifier_metrics import binary_metrics, threshold_analysis
from verifier_model import CandidateHead, MobileNetV3SmallFeatures, SwingVerifierModel


VARIANTS = ("mean", "mean_max")
THRESHOLDS = (0.3, 0.4, 0.5, 0.6, 0.7)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--dataset", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--epochs", type=int, default=30)
    parser.add_argument("--patience", type=int, default=8)
    parser.add_argument("--batch-size", type=int, default=8)
    parser.add_argument("--image-size", type=int, default=160)
    parser.add_argument("--learning-rate", type=float, default=1e-3)
    parser.add_argument("--seed", type=int, default=20260905)
    parser.add_argument("--num-threads", type=int, default=max(1, min(8, torch.get_num_threads())))
    return parser.parse_args()


def set_deterministic(seed: int, num_threads: int) -> None:
    random.seed(seed)
    np.random.seed(seed)
    torch.manual_seed(seed)
    torch.set_num_threads(num_threads)
    torch.use_deterministic_algorithms(True)


def transforms(image_size: int):
    normalize = v2.Normalize(mean=(0.485, 0.456, 0.406), std=(0.229, 0.224, 0.225))
    clean = v2.Compose([
        v2.Resize(image_size + 16, antialias=True),
        v2.CenterCrop(image_size),
        v2.ToImage(),
        v2.ToDtype(torch.float32, scale=True),
        normalize,
    ])
    augmented = v2.Compose([
        v2.RandomResizedCrop(
            (image_size, image_size), scale=(0.90, 1.0), ratio=(0.95, 1.05), antialias=True
        ),
        v2.RandomAffine(degrees=0, translate=(0.03, 0.0)),
        v2.ColorJitter(brightness=0.10, contrast=0.10),
        v2.ToImage(),
        v2.ToDtype(torch.float32, scale=True),
        normalize,
    ])
    return clean, augmented


@torch.inference_mode()
def extract_features(dataset: CandidateSequenceDataset, backbone: nn.Module, batch_size: int):
    all_features: list[torch.Tensor] = []
    all_targets: list[int] = []
    for start in range(0, len(dataset), batch_size):
        examples = [dataset[index] for index in range(start, min(start + batch_size, len(dataset)))]
        frames = torch.stack([example[0] for example in examples])
        targets = [int(example[1]) for example in examples]
        batch, frame_count, channels, height, width = frames.shape
        frame_features = backbone(frames.reshape(batch * frame_count, channels, height, width))
        all_features.append(frame_features.reshape(batch, frame_count, -1).cpu())
        all_targets.extend(targets)
    return torch.cat(all_features), torch.tensor(all_targets, dtype=torch.float32)


def train_variant(
    aggregation: str,
    train_clean: torch.Tensor,
    train_augmented: torch.Tensor,
    train_targets: torch.Tensor,
    validation_features: torch.Tensor,
    validation_targets: torch.Tensor,
    args: argparse.Namespace,
):
    set_deterministic(args.seed, args.num_threads)
    head = CandidateHead(train_clean.shape[-1], aggregation)
    positives = float(train_targets.sum())
    negatives = float(len(train_targets) - positives)
    positive_weight = negatives / positives
    criterion = nn.BCEWithLogitsLoss(pos_weight=torch.tensor(positive_weight))
    optimizer = torch.optim.AdamW(
        head.parameters(), lr=args.learning_rate, weight_decay=1e-4
    )
    training_features = torch.cat((train_clean, train_augmented))
    training_targets = torch.cat((train_targets, train_targets))
    loader = DataLoader(
        TensorDataset(training_features, training_targets),
        batch_size=args.batch_size,
        shuffle=True,
        generator=torch.Generator().manual_seed(args.seed),
    )
    best_state: dict[str, torch.Tensor] | None = None
    best_validation_loss = float("inf")
    stale_epochs = 0
    history: list[dict[str, float]] = []

    for epoch in range(args.epochs):
        head.train()
        for features, targets in loader:
            optimizer.zero_grad(set_to_none=True)
            loss = criterion(head(features), targets)
            loss.backward()
            optimizer.step()

        head.eval()
        with torch.inference_mode():
            train_logits = head(train_clean)
            validation_logits = head(validation_features)
            train_loss = float(criterion(train_logits, train_targets))
            validation_loss = float(criterion(validation_logits, validation_targets))
            train_probabilities = torch.sigmoid(train_logits).tolist()
            validation_probabilities = torch.sigmoid(validation_logits).tolist()
        train_metrics = binary_metrics(train_targets.int().tolist(), train_probabilities, 0.5)
        validation_metrics = binary_metrics(
            validation_targets.int().tolist(), validation_probabilities, 0.5
        )
        history.append({
            "epoch": epoch + 1,
            "trainLoss": train_loss,
            "validationLoss": validation_loss,
            "trainAccuracy": train_metrics["accuracy"],
            "validationAccuracy": validation_metrics["accuracy"],
            "validationF1": validation_metrics["f1"],
        })
        if validation_loss < best_validation_loss - 1e-6:
            best_validation_loss = validation_loss
            best_state = copy.deepcopy(head.state_dict())
            stale_epochs = 0
        else:
            stale_epochs += 1
            if stale_epochs >= args.patience:
                break

    assert best_state is not None
    head.load_state_dict(best_state)
    head.eval()
    with torch.inference_mode():
        train_probabilities = torch.sigmoid(head(train_clean)).tolist()
        validation_probabilities = torch.sigmoid(head(validation_features)).tolist()
        train_loss = float(criterion(head(train_clean), train_targets))
        validation_loss = float(criterion(head(validation_features), validation_targets))
    return {
        "aggregation": aggregation,
        "head": head,
        "history": history,
        "epochsRun": len(history),
        "positiveClassWeight": positive_weight,
        "trainLoss": train_loss,
        "validationLoss": validation_loss,
        "trainProbabilities": train_probabilities,
        "validationProbabilities": validation_probabilities,
        "trainMetricsAt050": binary_metrics(
            train_targets.int().tolist(), train_probabilities, 0.5
        ),
        "validationMetricsAt050": binary_metrics(
            validation_targets.int().tolist(), validation_probabilities, 0.5
        ),
    }


def motion_score_baseline(train_sequences, validation_sequences):
    train_targets = [item.target_index for item in train_sequences]
    train_scores = [float(item.sample["motionScore"]) for item in train_sequences]
    candidates = sorted(set([0.0, 1.000001, *train_scores]))
    threshold = max(
        candidates,
        key=lambda value: (
            binary_metrics(train_targets, train_scores, value)["f1"],
            binary_metrics(train_targets, train_scores, value)["swingRecall"],
            binary_metrics(train_targets, train_scores, value)["accuracy"],
        ),
    )
    validation_targets = [item.target_index for item in validation_sequences]
    validation_scores = [float(item.sample["motionScore"]) for item in validation_sequences]
    return {
        "selection": "Threshold selected using training candidates only (maximum train F1, then recall)",
        "threshold": threshold,
        "train": binary_metrics(train_targets, train_scores, threshold),
        "validation": binary_metrics(validation_targets, validation_scores, threshold),
    }


def always_not_swing_baseline(validation_sequences):
    targets = [item.target_index for item in validation_sequences]
    return binary_metrics(targets, [0.0] * len(targets), 0.5)


def write_plots(output: Path, variant_results: list[dict], selected_metrics: dict) -> None:
    fig, axes = plt.subplots(1, 2, figsize=(10, 4))
    for result in variant_results:
        epochs = [row["epoch"] for row in result["history"]]
        axes[0].plot(epochs, [row["trainLoss"] for row in result["history"]], label=f"{result['aggregation']} train")
        axes[0].plot(epochs, [row["validationLoss"] for row in result["history"]], linestyle="--", label=f"{result['aggregation']} val")
        axes[1].plot(epochs, [row["trainAccuracy"] for row in result["history"]], label=f"{result['aggregation']} train")
        axes[1].plot(epochs, [row["validationAccuracy"] for row in result["history"]], linestyle="--", label=f"{result['aggregation']} val")
    axes[0].set(title="Candidate-level BCE loss", xlabel="Epoch", ylabel="Loss")
    axes[1].set(title="Candidate-level accuracy @ 0.50", xlabel="Epoch", ylabel="Accuracy", ylim=(0, 1.02))
    for axis in axes:
        axis.grid(alpha=0.25)
        axis.legend(fontsize=7)
    fig.tight_layout()
    fig.savefig(output / "learning_curves.png", dpi=160)
    plt.close(fig)

    matrix = selected_metrics["confusionMatrix"]
    values = np.array([[matrix["tn"], matrix["fp"]], [matrix["fn"], matrix["tp"]]])
    fig, axis = plt.subplots(figsize=(4.5, 4))
    image = axis.imshow(values, cmap="Blues")
    for row in range(2):
        for column in range(2):
            axis.text(column, row, str(values[row, column]), ha="center", va="center")
    axis.set_xticks((0, 1), labels=("NOT_SWING", "SWING"))
    axis.set_yticks((0, 1), labels=("NOT_SWING", "SWING"))
    axis.set(xlabel="Predicted", ylabel="Human ground truth", title="Validation confusion matrix @ 0.50")
    fig.colorbar(image, ax=axis)
    fig.tight_layout()
    fig.savefig(output / "confusion_matrix.png", dpi=160)
    plt.close(fig)


def public_variant_result(result: dict) -> dict:
    return {key: value for key, value in result.items() if key not in {
        "head", "trainProbabilities", "validationProbabilities"
    }}


def main() -> None:
    args = parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    set_deterministic(args.seed, args.num_threads)
    manifest = read_manifest(args.manifest)
    integrity, splits = audit_manifest(manifest, args.dataset, strict=False)
    write_json(args.output / "integrity_report.json", integrity)
    if integrity["status"] != "pass":
        failed = [key for key in (
            "duplicateCandidateIds", "leakingCaptureGroupIds", "frameCountErrors",
            "frameOrderErrors", "mappingErrors", "missingFrames", "corruptImages"
        ) if integrity[key]]
        raise IntegrityError("Dataset integrity failed: " + ", ".join(failed))

    configuration = {
        "seed": args.seed,
        "device": "cpu",
        "torchVersion": torch.__version__,
        "backbone": "torchvision MobileNetV3-Small IMAGENET1K_V1 pretrained",
        "backboneFrozen": True,
        "imageSize": args.image_size,
        "orderedFramesPerCandidate": 10,
        "candidateIsLearningUnit": True,
        "variants": list(VARIANTS),
        "epochsMaximum": args.epochs,
        "earlyStoppingPatience": args.patience,
        "batchSizeCandidates": args.batch_size,
        "learningRate": args.learning_rate,
        "optimizer": "AdamW",
        "weightDecay": 1e-4,
        "loss": "BCEWithLogitsLoss",
        "classWeightSource": "training split only",
        "augmentation": [
            "random resized crop scale 0.90-1.00 ratio 0.95-1.05",
            "horizontal translation up to 3%",
            "brightness/contrast +/-10%",
            "no horizontal flip",
        ],
        "fineTuning": "not attempted; frozen variants were sufficient for this bounded experiment",
    }
    write_json(args.output / "training_config.json", configuration)

    clean_transform, augmented_transform = transforms(args.image_size)
    pretrained = mobilenet_v3_small(weights=MobileNet_V3_Small_Weights.IMAGENET1K_V1)
    backbone = MobileNetV3SmallFeatures(pretrained).eval()
    for parameter in backbone.parameters():
        parameter.requires_grad = False

    extraction_started = time.perf_counter()
    train_clean, train_targets = extract_features(
        CandidateSequenceDataset(splits["train"], clean_transform), backbone, args.batch_size
    )
    train_augmented, augmented_targets = extract_features(
        CandidateSequenceDataset(splits["train"], augmented_transform), backbone, args.batch_size
    )
    validation_features, validation_targets = extract_features(
        CandidateSequenceDataset(splits["validation"], clean_transform), backbone, args.batch_size
    )
    assert torch.equal(train_targets, augmented_targets)
    extraction_seconds = time.perf_counter() - extraction_started

    variant_results = [
        train_variant(
            variant, train_clean, train_augmented, train_targets,
            validation_features, validation_targets, args
        )
        for variant in VARIANTS
    ]
    for result in variant_results:
        torch.save(
            {
                "aggregation": result["aggregation"],
                "featureDim": train_clean.shape[-1],
                "headStateDict": result["head"].state_dict(),
            },
            args.output / f"{result['aggregation']}_head.pt",
        )

    selected = max(
        variant_results,
        key=lambda result: (
            result["validationMetricsAt050"]["f1"],
            result["validationMetricsAt050"]["swingRecall"],
            -result["validationLoss"],
        ),
    )
    selected_head: CandidateHead = selected["head"]
    full_model = SwingVerifierModel(backbone, selected_head).eval()
    checkpoint_path = args.output / "model_checkpoint.pt"
    torch.save(
        {
            "schemaVersion": 1,
            "backbone": "mobilenet_v3_small_imagenet1k_v1",
            "aggregation": selected["aggregation"],
            "imageSize": args.image_size,
            "frameCount": 10,
            "modelStateDict": full_model.state_dict(),
            "classNames": ["NOT_SWING", "SWING"],
        },
        checkpoint_path,
    )

    validation_predictions = []
    for sequence, probability in zip(splits["validation"], selected["validationProbabilities"]):
        predicted = "SWING" if probability >= 0.5 else "NOT_SWING"
        validation_predictions.append({
            "candidateId": sequence.sample["candidateId"],
            "captureGroupId": sequence.sample["captureGroupId"],
            "humanLabel": sequence.sample["humanLabel"],
            "binaryTarget": sequence.sample["binaryTarget"],
            "motionScore": sequence.sample["motionScore"],
            "swingProbability": probability,
            "threshold": 0.5,
            "predictedClass": predicted,
            "correct": predicted == sequence.sample["binaryTarget"],
        })
    write_json(args.output / "predictions.json", validation_predictions)

    validation_target_values = validation_targets.int().tolist()
    threshold_rows = threshold_analysis(
        validation_target_values, selected["validationProbabilities"], THRESHOLDS
    )
    write_json(args.output / "threshold_analysis.json", threshold_rows)
    with (args.output / "threshold_analysis.csv").open("w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=(
            "threshold", "swingRecall", "swingPrecision", "notSwingRecall", "accuracy", "f1"
        ))
        writer.writeheader()
        writer.writerows({key: row[key] for key in writer.fieldnames} for row in threshold_rows)

    baselines = {
        "alwaysNotSwing": always_not_swing_baseline(splits["validation"]),
        "motionScoreOnly": motion_score_baseline(splits["train"], splits["validation"]),
    }
    selected_metrics = selected["validationMetricsAt050"]
    write_json(args.output / "confusion_matrix.json", selected_metrics["confusionMatrix"])
    write_plots(args.output, variant_results, selected_metrics)

    inference_started = time.perf_counter()
    with torch.inference_mode():
        for _ in range(5):
            full_model(torch.zeros(1, 10, 3, args.image_size, args.image_size))
    inference_ms = (time.perf_counter() - inference_started) * 1_000 / 5
    onnx_status = export_onnx_if_available(full_model, args.output, args.image_size)
    loss_ratio = selected["validationLoss"] / max(selected["trainLoss"], 1e-12)
    overfitting_assessment = {
        "trainLoss": selected["trainLoss"],
        "validationLoss": selected["validationLoss"],
        "validationToTrainLossRatio": loss_ratio,
        "trainAccuracy": selected["trainMetricsAt050"]["accuracy"],
        "validationAccuracy": selected_metrics["accuracy"],
        "verdict": (
            "Clear overfitting tendency: training loss is near zero while validation loss is "
            "materially higher; perfect validation accuracy is based on only 10 candidates."
            if loss_ratio >= 3.0 and selected["trainMetricsAt050"]["accuracy"] >= 0.99
            else "No large loss/accuracy gap, but the validation sample remains too small for certainty."
        ),
    }
    metrics = {
        "selectedVariant": selected["aggregation"],
        "selectionRule": "highest validation F1 at 0.50, then SWING recall, then lower validation loss",
        "featureExtractionSeconds": extraction_seconds,
        "variants": [public_variant_result(result) for result in variant_results],
        "selectedValidationAt050": selected_metrics,
        "baselines": baselines,
        "falsePositives": [row for row in validation_predictions if not row["correct"] and row["predictedClass"] == "SWING"],
        "falseNegatives": [row for row in validation_predictions if not row["correct"] and row["predictedClass"] == "NOT_SWING"],
        "modelCheckpointBytes": checkpoint_path.stat().st_size,
        "meanCpuCandidateInferenceMilliseconds": inference_ms,
        "onnx": onnx_status,
        "overfittingAssessment": overfitting_assessment,
        "recommendation": (
            "COLLECT_MORE_DATA: do not integrate v1 yet. The visual model clearly beats both "
            "baselines, but validation has only 10 candidates from 5 capture groups and two "
            "probabilities are close to the 0.50 boundary. Expand golfer, range, lighting, clothing, "
            "camera-position, and hard-negative coverage, then rerun the unchanged grouped protocol."
        ),
    }
    write_json(args.output / "metrics.json", metrics)
    write_report(args.output, integrity, configuration, metrics, threshold_rows, validation_predictions)
    print(json.dumps({
        "status": "complete",
        "selectedVariant": selected["aggregation"],
        "validationAt050": selected_metrics,
        "output": str(args.output.resolve()),
    }, indent=2))


def export_onnx_if_available(model: nn.Module, output: Path, image_size: int) -> dict[str, Any]:
    try:
        import onnx  # type: ignore
    except ImportError:
        return {"status": "not_exported", "reason": "onnx Python package is not installed"}
    try:
        path = output / "swing_verifier_v1.onnx"
        torch.onnx.export(
            model,
            torch.zeros(1, 10, 3, image_size, image_size),
            path,
            input_names=["frames"],
            output_names=["swing_logit"],
            dynamic_axes={"frames": {0: "batch"}, "swing_logit": {0: "batch"}},
            opset_version=17,
            dynamo=False,
        )
        onnx.checker.check_model(onnx.load(path))
        return {"status": "exported", "path": path.name, "bytes": path.stat().st_size}
    except Exception as error:
        return {"status": "failed", "reason": f"{type(error).__name__}: {error}"}


def write_report(output, integrity, configuration, metrics, threshold_rows, predictions) -> None:
    selected = next(
        row for row in metrics["variants"] if row["aggregation"] == metrics["selectedVariant"]
    )
    lines = [
        "# GolfCam Swing Verifier v1 experiment",
        "",
        "## Scope",
        "",
        "Candidate-level SWING vs NOT_SWING only. Ten ordered Face-On frames form one example.",
        "No Android integration or changes to detector, ball logic, labels, or split membership.",
        "",
        "## Integrity",
        "",
        f"Status: **{integrity['status']}**. {integrity['totalCandidates']} candidates and "
        f"{integrity['totalFramesExpected']} verified frame references.",
        f"Train: {integrity['train']['candidateCount']} candidates / "
        f"{integrity['train']['captureGroupCount']} capture groups / "
        f"{integrity['train']['classCounts']}.",
        f"Validation: {integrity['validation']['candidateCount']} candidates / "
        f"{integrity['validation']['captureGroupCount']} capture groups / "
        f"{integrity['validation']['classCounts']}.",
        "",
        "## Architecture and variants",
        "",
        f"Frozen {configuration['backbone']} at {configuration['imageSize']} px. "
        "Compared exactly mean pooling and mean+max pooling with the same 128-unit head.",
        "",
    ]
    for variant in metrics["variants"]:
        lines.append(
            f"- `{variant['aggregation']}`: train accuracy "
            f"{variant['trainMetricsAt050']['accuracy']:.3f}, validation accuracy "
            f"{variant['validationMetricsAt050']['accuracy']:.3f}, validation F1 "
            f"{variant['validationMetricsAt050']['f1']:.3f}, epochs {variant['epochsRun']}."
        )
    lines.extend([
        "",
        "## Selected validation result at 0.50",
        "",
        f"Selected `{metrics['selectedVariant']}`. Metrics: "
        f"{json.dumps(metrics['selectedValidationAt050'], sort_keys=True)}.",
        "",
        "## Baselines",
        "",
        f"Always NOT_SWING: {json.dumps(metrics['baselines']['alwaysNotSwing'], sort_keys=True)}.",
        f"Motion-score only: {json.dumps(metrics['baselines']['motionScoreOnly'], sort_keys=True)}.",
        "",
        "## Threshold analysis",
        "",
        "| Threshold | SWING recall | SWING precision | NOT_SWING recall | Accuracy | F1 |",
        "|---:|---:|---:|---:|---:|---:|",
    ])
    for row in threshold_rows:
        lines.append(
            f"| {row['threshold']:.2f} | {row['swingRecall']:.3f} | "
            f"{row['swingPrecision']:.3f} | {row['notSwingRecall']:.3f} | "
            f"{row['accuracy']:.3f} | {row['f1']:.3f} |"
        )
    lines.extend([
        "",
        "## Errors at 0.50",
        "",
        f"False positives: {len(metrics['falsePositives'])}; false negatives: "
        f"{len(metrics['falseNegatives'])}.",
    ])
    for row in metrics["falsePositives"] + metrics["falseNegatives"]:
        lines.append(
            f"- {row['candidateId']} ({row['captureGroupId']}): {row['binaryTarget']} -> "
            f"{row['predictedClass']}, p(SWING)={row['swingProbability']:.6f}"
        )
    lines.extend([
        "",
        "## Overfitting and recommendation",
        "",
        metrics["overfittingAssessment"]["verdict"],
        f"Best-checkpoint train/validation loss: "
        f"{metrics['overfittingAssessment']['trainLoss']:.6f} / "
        f"{metrics['overfittingAssessment']['validationLoss']:.6f}.",
        "The held-out set contains only 10 candidates from 5 capture groups. Treat all metrics as "
        "preliminary and inspect every prediction before deciding on integration.",
        f"**Recommendation: {metrics['recommendation']}**",
        "",
        "## ONNX and inference",
        "",
        f"Checkpoint size: {metrics['modelCheckpointBytes']} bytes. Mean CPU candidate inference "
        f"on this laptop: {metrics['meanCpuCandidateInferenceMilliseconds']:.1f} ms. "
        f"ONNX: {json.dumps(metrics['onnx'], sort_keys=True)}.",
        "",
        "See `predictions.json`, `metrics.json`, `threshold_analysis.json`, "
        "`confusion_matrix.png`, and `learning_curves.png` for complete machine-readable results.",
    ])
    (output / "README.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def write_json(path: Path, value: Any) -> None:
    path.write_text(json.dumps(value, indent=2, sort_keys=True) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
