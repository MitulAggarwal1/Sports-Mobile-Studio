# Swing Verifier tooling

## Export the frozen v2 checkpoint

Run from the repository root with the training Python environment plus
`onnx==1.17.0` and `onnxruntime==1.22.0` installed (retain the training environment's
NumPy version). No training or pretrained-weight download occurs:

```powershell
python tools/swing_verifier/export_onnx.py `
  --checkpoint tools/swing_verifier/runs/v2/model_checkpoint.pt `
  --manifest training-manifest.json `
  --dataset swing-verifier-dataset `
  --output tools/swing_verifier/runs/v2/swing_verifier_v2.onnx
```

The exporter requires v2 metadata, all checkpoint keys and tensor dimensions, and
33 unique validation candidates. It reuses `train.transforms(160)[0]` and the
training candidate loader. Both CPU engines receive the identical tensor for each
candidate. Acceptance requires maximum probability error <= 1e-4, 33/33 class
matches at 0.50, and TP=12, TN=20, FP=0, FN=1 in both engines. Failed parity exits
nonzero and does not publish the staged model. The two JSON reports next to the
output contain every prediction, acceptance results, environment versions, and
checkpoint/ONNX SHA-256 hashes. Existing training outputs are never rewritten.
Repeat exports are byte deterministic within the recorded dependency environment;
cross-version byte identity is not promised.

### Android inference contract for the next step

- Use one contiguous float32 input named `frames`, shape `[1,10,3,160,160]`
  (batch, ordered frame, RGB channel, height, width), without dynamic dimensions.
- Read `frame_000.jpg` through `frame_009.jpg` in that order. Decode to RGB without
  EXIF rotation. Resize with PIL-equivalent bilinear antialiasing so the shorter
  edge is 176; the longer edge is `int(176 * long / short)`. Center crop 160x160
  using `int(round((dimension - 160) / 2.0))` offsets, rounding ties to even.
- Convert RGB bytes to float32, divide by 255, then normalize each channel by
  `(value - mean) / std`, with mean `[0.485,0.456,0.406]` and std
  `[0.229,0.224,0.225]`. Store CHW planes for each frame. Do not stretch directly
  to 160x160. Android's decoder/resizer must be checked against these reference
  tensors when integrated; this export verifies desktop CPU execution only.
- Read float32 output `swing_logit`, shape `[1]`. Apply
  `P(SWING) = 1 / (1 + exp(-logit))`. Predict `SWING` at probability >= 0.50,
  otherwise `NOT_SWING`. Do not apply softmax or sigmoid twice.
- The shared MobileNetV3-Small produces 576 features per frame; concatenate mean
  and max across ten frames into 1152 features, then use Linear(1152,128), ReLU,
  disabled evaluation-mode Dropout(0.2), Linear(128,1).
- The graph uses standard ONNX operators and opset 17. See the
  [ONNX Runtime compatibility table](https://onnxruntime.ai/docs/reference/compatibility.html)
  for runtime support (opset 17 is supported from ONNX Runtime 1.12).

Verify with `python -m pytest tools/swing_verifier`,
`python -m py_compile tools/swing_verifier/export_onnx.py`, and `git diff --check`.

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
