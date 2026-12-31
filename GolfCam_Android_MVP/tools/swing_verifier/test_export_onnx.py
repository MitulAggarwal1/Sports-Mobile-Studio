"""Frozen v2 export contract, rejection paths, and real ONNX inference tests."""

import json
from pathlib import Path

import numpy as np
import onnx
import pytest
import torch
from PIL import Image

import export_onnx
from export_onnx import (
    INPUT_SHAPE, candidate_tensor, cpu_session, evaluate, export_model,
    load_checkpoint, parity_summary, predicted_class, sha256, swing_probability,
)
from train import set_deterministic, transforms
from verifier_data import CandidateSequenceDataset, audit_manifest, candidate_sequences, read_manifest

ROOT = Path(__file__).resolve().parents[2]
CHECKPOINT = ROOT / "tools/swing_verifier/runs/v2/model_checkpoint.pt"


@pytest.fixture(scope="module")
def checkpoint(tmp_path_factory):
    """Exercise the same tensor contract without distributing pretrained weights."""
    set_deterministic(20260905, 1)
    net = export_onnx.SwingVerifierModel(
        export_onnx.MobileNetV3SmallFeatures(export_onnx.mobilenet_v3_small(weights=None)),
        export_onnx.CandidateHead(576, "mean_max", hidden_dim=128),
    )
    path = tmp_path_factory.mktemp("synthetic") / "fixture.pt"
    torch.save({**export_onnx.CHECKPOINT_METADATA, "modelStateDict": net.state_dict()}, path)
    return path


@pytest.fixture(scope="module")
def model(checkpoint):
    set_deterministic(20260905, 1)
    return load_checkpoint(checkpoint)


def test_checkpoint_loads_exact_architecture(model, checkpoint):
    state = torch.load(checkpoint, map_location="cpu", weights_only=True)["modelStateDict"]
    assert state.keys() == model.state_dict().keys()
    for key, tensor in model.state_dict().items():
        assert torch.equal(state[key], tensor), key
    assert model.head.aggregation == "mean_max"
    assert model.head.classifier[0].weight.shape == (128, 1152)
    assert model.head.classifier[3].weight.shape == (1, 128)
    assert all(not module.training for module in model.modules())
    assert all(not parameter.requires_grad for parameter in model.parameters())


@pytest.mark.parametrize("mutation", ["missing", "unexpected", "shape", "aggregation", "imageSize", "frameCount", "classNames", "backbone"])
def test_incompatible_checkpoint_rejected(tmp_path, mutation, checkpoint):
    checkpoint = torch.load(checkpoint, map_location="cpu", weights_only=True)
    state = checkpoint["modelStateDict"]
    if mutation == "missing":
        del state["head.classifier.3.bias"]
    elif mutation == "unexpected":
        state["extra"] = torch.zeros(1)
    elif mutation == "shape":
        state["head.classifier.0.weight"] = torch.zeros(64, 1152)
    else:
        checkpoint[mutation] = "invalid"
    path = tmp_path / "invalid.pt"
    torch.save(checkpoint, path)
    with pytest.raises((ValueError, RuntimeError)):
        load_checkpoint(path)


def test_candidate_shape_frame_order_and_preprocessing(tmp_path):
    paths = []
    for index in range(10):
        path = tmp_path / f"frame_{index:03d}.jpg"
        Image.new("RGB", (221, 193), (index * 20, 50, 100)).save(path, format="PNG")
        paths.append(path.name)
    sample = {"frameFiles": paths, "candidateId": "ordered", "binaryTarget": "SWING"}
    sequences = candidate_sequences({"validation": [sample]}, tmp_path)["validation"]
    dataset = CandidateSequenceDataset(sequences, transforms(160)[0])
    tensor = candidate_tensor(dataset, 0)
    assert list(tensor.shape) == INPUT_SHAPE
    assert tensor.dtype == torch.float32
    assert tensor.is_contiguous()
    mean = torch.tensor([0.485, 0.456, 0.406])[:, None, None]
    std = torch.tensor([0.229, 0.224, 0.225])[:, None, None]
    for index in range(10):
        expected = (torch.tensor([index * 20, 50, 100])[:, None, None] / 255 - mean) / std
        torch.testing.assert_close(tensor[0, index], expected.expand(3, 160, 160))
    # A nonuniform, nonsquare image also checks resize/crop geometry independently.
    pixels = np.random.default_rng(7).integers(0, 256, (193, 221, 3), dtype=np.uint8)
    image = Image.fromarray(pixels)
    resized = image.resize((int(176 * 221 / 193), 176), Image.Resampling.BILINEAR)
    left, top = round((resized.width - 160) / 2), round((resized.height - 160) / 2)
    cropped = resized.crop((left, top, left + 160, top + 160))
    expected = (torch.from_numpy(np.array(cropped)).permute(2, 0, 1).float().mul(1.0 / 255) - mean) / std
    torch.testing.assert_close(transforms(160)[0](image), expected, rtol=0, atol=0)


def test_reversed_frame_order_rejected(tmp_path):
    sample = {"candidateId": "bad", "captureGroupId": "g", "humanLabel": "REAL_SWING",
              "binaryTarget": "SWING", "frameFiles": [f"frame_{i:03d}.jpg" for i in reversed(range(10))]}
    with pytest.raises(ValueError, match="frameOrderErrors"):
        audit_manifest({"validation": [sample]}, tmp_path)


@pytest.mark.parametrize("logit", [-1000, -2, 0, 2, 1000])
def test_sigmoid_semantics(logit):
    assert swing_probability(logit) == pytest.approx(torch.sigmoid(torch.tensor(float(logit))).item(), abs=1e-7)
    assert predicted_class(swing_probability(logit)) == ("SWING" if logit >= 0 else "NOT_SWING")


def test_nonfinite_logit_rejected():
    with pytest.raises(ValueError):
        swing_probability(float("nan"))


def test_onnx_checker_deterministic_export_and_synthetic_candidate_parity(model, tmp_path):
    first, second = tmp_path / "first.onnx", tmp_path / "second.onnx"
    contract = export_model(model, first)
    export_model(model, second)
    assert sha256(first) == sha256(second)
    onnx.checker.check_model(onnx.load(str(first)), full_check=True)
    assert contract["input"]["shape"] == INPUT_SHAPE
    assert contract["output"]["shape"] == [1]
    frames = []
    for index in range(10):
        path = tmp_path / f"frame_{index:03d}.jpg"
        Image.new("RGB", (180, 200), (20 * index, 50, 100)).save(path)
        frames.append(path.name)
    sample = {"frameFiles": frames, "candidateId": "synthetic", "humanLabel": "REAL_SWING",
              "binaryTarget": "SWING"}
    sequences = candidate_sequences({"validation": [sample]}, tmp_path)["validation"]
    dataset = CandidateSequenceDataset(sequences, transforms(160)[0])
    rows = evaluate(model, cpu_session(first), dataset)
    assert rows[0]["absoluteDifference"] <= 1e-4
    assert rows[0]["classMatch"]
    assert parity_summary(rows)["status"] == "fail"  # Partial validation cannot pass.


def test_acceptance_requires_full_parity():
    rows = []
    for index in range(33):
        probability = 0.9 if index < 12 else 0.1
        rows.append({"candidateId": str(index), "binaryTarget": "SWING" if index < 13 else "NOT_SWING",
                     "pytorchSwingProbability": probability, "onnxSwingProbability": probability,
                     "absoluteDifference": 0.0, "classMatch": True})
    assert parity_summary(rows)["status"] == "pass"
    rows[0]["absoluteDifference"] = 0.001
    assert parity_summary(rows)["status"] == "fail"
    rows[0]["absoluteDifference"] = 0.0
    rows[0]["classMatch"] = False
    assert parity_summary(rows)["status"] == "fail"
    rows[0]["classMatch"] = True
    rows[0]["onnxSwingProbability"] = 0.1
    assert parity_summary(rows)["status"] == "fail"


def test_failed_parity_reports_failure_without_replacing_output(tmp_path, monkeypatch, model, checkpoint):
    output = tmp_path / "model.onnx"
    output.write_bytes(b"existing artifact")
    monkeypatch.setattr(export_onnx, "load_checkpoint", lambda path: model)
    monkeypatch.setattr(export_onnx, "evaluate", lambda *args: [])
    monkeypatch.setattr(export_onnx, "read_manifest", lambda path: {})
    monkeypatch.setattr(export_onnx, "audit_manifest", lambda *args: ({}, {"validation": [None] * 33}))
    manifest = tmp_path / "manifest.json"
    manifest.write_text("{}")
    with pytest.raises(ValueError, match="parity failed"):
        export_onnx.run_export(checkpoint, manifest,
                               ROOT / "swing-verifier-dataset", output)
    assert output.read_bytes() == b"existing artifact"
    report = json.loads((tmp_path / "onnx_export_report.json").read_text())
    predictions = json.loads((tmp_path / "onnx_parity_predictions.json").read_text())
    assert report["status"] == predictions["status"] == "fail"
    assert report["checkpointSha256"] == predictions["checkpointSha256"] == sha256(checkpoint)
    assert not list(tmp_path.glob("onnx-export-*"))


def test_original_frozen_export_and_candidate_parity_when_available(tmp_path):
    manifest = ROOT / "training-manifest.json"
    dataset = ROOT / "swing-verifier-dataset"
    if not (CHECKPOINT.exists() and manifest.exists() and dataset.exists()):
        pytest.skip("Frozen checkpoint, manifest and private validation frames withheld")
    report = export_onnx.run_export(CHECKPOINT, manifest, dataset, tmp_path / "frozen.onnx")
    assert report["status"] == "pass"
    assert report["classMatchCount"] == 33
