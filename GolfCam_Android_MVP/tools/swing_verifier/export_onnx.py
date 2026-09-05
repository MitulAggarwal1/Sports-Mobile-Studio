#!/usr/bin/env python3
"""Export frozen v2 on CPU; require full validation parity before publishing ONNX.

Input frames: float32 [1,10,3,160,160], ordered frame_000.jpg..frame_009.jpg.
Reuse train.transforms(160)'s clean PIL RGB preprocessing. Output swing_logit:
float32 [1]. Android must apply sigmoid, then classify SWING when p >= 0.50.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import tempfile
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch
import torchvision
from torchvision.models import mobilenet_v3_small

from train import set_deterministic, transforms
from verifier_data import CandidateSequenceDataset, audit_manifest, read_manifest
from verifier_metrics import binary_metrics
from verifier_model import CandidateHead, MobileNetV3SmallFeatures, SwingVerifierModel

INPUT_SHAPE = [1, 10, 3, 160, 160]
OPSET = 17
EXPECTED_MATRIX = {"tp": 12, "tn": 20, "fp": 0, "fn": 1}
CHECKPOINT_METADATA = {
    "schemaVersion": 1,
    "backbone": "mobilenet_v3_small_imagenet1k_v1",
    "aggregation": "mean_max",
    "imageSize": 160,
    "frameCount": 10,
    "classNames": ["NOT_SWING", "SWING"],
}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def load_checkpoint(path: Path) -> SwingVerifierModel:
    checkpoint = torch.load(path, map_location="cpu", weights_only=True)
    for key, expected in CHECKPOINT_METADATA.items():
        if checkpoint.get(key) != expected:
            raise ValueError(f"Unsupported v2 checkpoint {key}: {checkpoint.get(key)!r}; expected {expected!r}")
    # No pretrained download: every backbone tensor comes from the checkpoint.
    model = SwingVerifierModel(
        MobileNetV3SmallFeatures(mobilenet_v3_small(weights=None)),
        CandidateHead(576, "mean_max", hidden_dim=128),
    )
    state = checkpoint["modelStateDict"]
    for key, tensor in state.items():
        if tensor.is_floating_point() and (tensor.dtype != torch.float32 or not torch.isfinite(tensor).all()):
            raise ValueError(f"Invalid checkpoint tensor: {key}")
    model.load_state_dict(state, strict=True)
    return model.cpu().eval().requires_grad_(False)


def candidate_tensor(dataset: CandidateSequenceDataset, index: int) -> torch.Tensor:
    frames = dataset[index][0].unsqueeze(0).contiguous()
    if list(frames.shape) != INPUT_SHAPE or frames.dtype != torch.float32:
        raise ValueError("Expected float32 candidate tensor [1,10,3,160,160]")
    return frames


def swing_probability(logit: float) -> float:
    if not math.isfinite(logit):
        raise ValueError("Non-finite SWING logit")
    if logit >= 0:
        return 1.0 / (1.0 + math.exp(-logit))
    exponential = math.exp(logit)
    return exponential / (1.0 + exponential)


def predicted_class(probability: float) -> str:
    return "SWING" if probability >= 0.5 else "NOT_SWING"


def export_model(model: SwingVerifierModel, path: Path) -> dict:
    with torch.inference_mode():
        torch.onnx.export(
            model, torch.zeros(INPUT_SHAPE), str(path),
            input_names=["frames"], output_names=["swing_logit"],
            opset_version=OPSET, dynamo=False, training=torch.onnx.TrainingMode.EVAL,
        )
    graph = onnx.load(str(path))
    onnx.checker.check_model(graph, full_check=True)
    if [(item.domain, item.version) for item in graph.opset_import] != [("", OPSET)]:
        raise ValueError("Expected only standard ONNX opset 17")
    if any(node.domain not in ("", "ai.onnx") for node in graph.graph.node):
        raise ValueError("Custom ONNX operators are not allowed")
    def contract(value):
        tensor = value.type.tensor_type
        if tensor.elem_type != onnx.TensorProto.FLOAT:
            raise ValueError("ONNX input/output must be float32")
        return {"name": value.name, "shape": [dim.dim_value for dim in tensor.shape.dim], "dtype": "float32"}
    inputs = [contract(value) for value in graph.graph.input]
    outputs = [contract(value) for value in graph.graph.output]
    if inputs != [{"name": "frames", "shape": INPUT_SHAPE, "dtype": "float32"}] or outputs != [{"name": "swing_logit", "shape": [1], "dtype": "float32"}]:
        raise ValueError("Unexpected ONNX input/output contract")
    return {"input": inputs[0], "output": outputs[0], "opset": OPSET,
            "irVersion": graph.ir_version, "checker": "pass", "customOperators": False}


def cpu_session(path: Path) -> ort.InferenceSession:
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    return ort.InferenceSession(str(path), sess_options=options, providers=["CPUExecutionProvider"])


def evaluate(model, session, dataset):
    rows = []
    with torch.inference_mode():
        for index, sequence in enumerate(dataset.sequences):
            tensor = candidate_tensor(dataset, index)
            pt = float(torch.sigmoid(model(tensor)).item())
            runtime_logit = session.run(["swing_logit"], {"frames": tensor.numpy()})[0]
            runtime = swing_probability(float(runtime_logit.item()))
            if not math.isfinite(pt):
                raise ValueError("Non-finite PyTorch probability")
            rows.append({
                "candidateId": sequence.sample["candidateId"],
                "humanLabel": sequence.sample["humanLabel"],
                "binaryTarget": sequence.sample["binaryTarget"],
                "pytorchSwingProbability": pt, "onnxSwingProbability": runtime,
                "absoluteDifference": abs(pt - runtime), "threshold": 0.5,
                "pytorchPredictedClass": predicted_class(pt),
                "onnxPredictedClass": predicted_class(runtime),
                "classMatch": predicted_class(pt) == predicted_class(runtime),
            })
    return rows


def parity_summary(rows):
    targets = [int(row["binaryTarget"] == "SWING") for row in rows]
    matrices = {name: binary_metrics(targets, [row[f"{name}SwingProbability"] for row in rows], 0.5)["confusionMatrix"] for name in ("pytorch", "onnx")}
    differences = [row["absoluteDifference"] for row in rows]
    maximum = max(differences, default=0.0)
    matches = sum(row["classMatch"] for row in rows)
    accepted = (len(rows) == 33 and len({row["candidateId"] for row in rows}) == 33
                and maximum <= 1e-4 and matches == 33
                and matrices["pytorch"] == matrices["onnx"] == EXPECTED_MATRIX)
    return {"status": "pass" if accepted else "fail", "candidateCount": len(rows),
            "maxAbsoluteProbabilityDifference": maximum,
            "meanAbsoluteProbabilityDifference": float(np.mean(differences)) if differences else None,
            "classMatchCount": matches, "confusionMatrices": matrices,
            "expectedFrozenV2ConfusionMatrix": EXPECTED_MATRIX,
            "probabilityTolerance": 1e-4, "threshold": 0.5}


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2, sort_keys=True, allow_nan=False) + "\n", encoding="utf-8")


def run_export(checkpoint: Path, manifest: Path, dataset: Path, output: Path):
    if output.suffix.lower() != ".onnx":
        raise ValueError("--output must have .onnx extension")
    if output.resolve().is_relative_to(dataset.resolve()):
        raise ValueError("Output must not be inside the dataset")
    set_deterministic(20260905, 1)
    checkpoint_hash = sha256(checkpoint)
    model = load_checkpoint(checkpoint)
    _, splits = audit_manifest(read_manifest(manifest), dataset)
    if len(splits["validation"]) != 33:
        raise ValueError("Frozen v2 requires exactly 33 validation candidates")
    validation = CandidateSequenceDataset(splits["validation"], transforms(160)[0])
    output.parent.mkdir(parents=True, exist_ok=True)
    report_path = output.parent / "onnx_export_report.json"
    predictions_path = output.parent / "onnx_parity_predictions.json"
    write_json(report_path, {"status": "in_progress", "checkpointSha256": checkpoint_hash})
    try:
        with tempfile.TemporaryDirectory(prefix="onnx-export-", dir=output.parent) as temporary:
            staging = Path(temporary) / output.name
            contract = export_model(model, staging)
            session = cpu_session(staging)
            rows = evaluate(model, session, validation)
            del session
            summary = parity_summary(rows)
            hashes = {"checkpointSha256": checkpoint_hash, "onnxSha256": sha256(staging)}
            if sha256(checkpoint) != checkpoint_hash:
                raise ValueError("Checkpoint changed during export")
            report = {
                **summary, **hashes, **contract,
                "checkpoint": str(checkpoint.resolve()), "modelPath": str(output.resolve()),
                "modelBytes": staging.stat().st_size, "manifestSha256": sha256(manifest),
                "architecture": {**CHECKPOINT_METADATA, "featureDim": 576, "classifierDimensions": [1152, 128, 1]},
                "preprocessing": {
                    "source": "train.transforms(160)[0] and CandidateSequenceDataset",
                    "frameOrder": "frame_000.jpg through frame_009.jpg",
                    "decode": "Pillow decode then convert RGB; no EXIF transpose",
                    "resize": "PIL bilinear antialias; shorter edge 176; longer edge int(176 * long / short)",
                    "crop": "160x160 center; offsets int(round((dimension - 160) / 2.0)), ties to even",
                    "tensor": "RGB CHW contiguous float32; uint8 / 255 then (x - mean) / std",
                    "mean": [0.485, 0.456, 0.406], "std": [0.229, 0.224, 0.225],
                },
                "outputSemantics": "One SWING logit. Apply sigmoid(z)=1/(1+exp(-z)); SWING if probability >= 0.50, otherwise NOT_SWING.",
                "versions": {"torch": torch.__version__, "torchvision": torchvision.__version__, "onnx": onnx.__version__, "onnxruntime": ort.__version__},
                "execution": "CPU only, single thread, deterministic PyTorch algorithms, legacy torch.onnx exporter",
                "opsetCompatibilityReference": "https://onnxruntime.ai/docs/reference/compatibility.html",
            }
            write_json(predictions_path, {**hashes, **summary, "predictions": rows})
            write_json(report_path, report)
            if summary["status"] != "pass":
                raise ValueError("ONNX parity failed; see reports. Output model was not published.")
            staging.replace(output)
        return report
    except Exception as error:
        report = json.loads(report_path.read_text(encoding="utf-8"))
        report.update(status="fail", error=f"{type(error).__name__}: {error}")
        write_json(report_path, report)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("checkpoint", "manifest", "dataset", "output"):
        parser.add_argument(f"--{name}", type=Path, required=True)
    report = run_export(**vars(parser.parse_args()))
    print(json.dumps(report, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
