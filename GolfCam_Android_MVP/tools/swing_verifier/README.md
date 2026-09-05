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
