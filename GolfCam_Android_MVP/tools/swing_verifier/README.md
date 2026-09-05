# Swing Verifier tooling

The future verifier has one job: decide whether a motion candidate visually contains a golf swing.
Its output is `SWING` or `NOT_SWING`. It does not classify real versus practice swings, inspect ball
movement, or choose trim timing.

Android exports ten deterministic Face-On JPEG frames per eligible candidate plus `metadata.json`.
Original detailed labels remain in metadata. `REAL_SWING` and `PRACTICE_SWING` map to `SWING`;
`NOT_A_SWING` maps to `NOT_SWING`. `PARTIAL_SWING` and `BAD_DETECTION` remain recorded but are
excluded from the binary v1 manifest.

Prepare a leakage-safe manifest:

```bash
python tools/swing_verifier/prepare_manifest.py path/to/swing-verifier-dataset/metadata.json --output training-manifest.json
```

Splits are deterministic and group-wise by `captureGroupId`; candidates or frames from one recording
can never cross train/validation boundaries. The next model step should load the frame paths from this
manifest, aggregate frame features per candidate, and train a lightweight binary classifier. Evaluate
only on the held-out capture groups using precision, recall, F1, the confusion matrix, and subtype error
counts from `evaluate.py`.

## Train Swing Verifier v1

Run from the `GolfCam_Android_MVP` directory in Windows PowerShell:

```powershell
python tools/swing_verifier/train.py `
  --manifest training-manifest.json `
  --dataset swing-verifier-dataset `
  --output tools/swing_verifier/runs/v1
```

The supplied manifest is authoritative: `train.py` never regenerates or changes split membership.
It first rejects missing/corrupt frames, non-ten-frame candidates, label mapping errors, duplicate IDs,
and capture-group leakage. One example and prediction is always one ordered ten-frame candidate.

V1 compares exactly two frozen ImageNet MobileNetV3-Small representations: mean temporal feature
pooling and concatenated mean+max pooling. It writes both head checkpoints, the selected full
checkpoint, candidate-level predictions, baselines, threshold analysis, plots, integrity results, and
an experiment report beneath the requested output directory. ONNX is attempted only when the
optional `onnx` Python package is already installed; Android integration is deliberately out of scope.

Run the offline tooling tests with:

```powershell
python -B -m unittest discover -s tools/swing_verifier -p "test_*.py" -v
```
