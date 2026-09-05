# GolfCam Swing Verifier v1 experiment

## Scope

Candidate-level SWING vs NOT_SWING only. Ten ordered Face-On frames form one example.
No Android integration or changes to detector, ball logic, labels, or split membership.

## Integrity

Status: **pass**. 71 candidates and 710 verified frame references.
Train: 61 candidates / 18 capture groups / {'NOT_SWING': 39, 'SWING': 22}.
Validation: 10 candidates / 5 capture groups / {'NOT_SWING': 5, 'SWING': 5}.

## Architecture and variants

Frozen torchvision MobileNetV3-Small IMAGENET1K_V1 pretrained at 160 px. Compared exactly mean pooling and mean+max pooling with the same 128-unit head.

- `mean`: train accuracy 1.000, validation accuracy 0.900, validation F1 0.909, epochs 28.
- `mean_max`: train accuracy 1.000, validation accuracy 1.000, validation F1 1.000, epochs 30.

## Selected validation result at 0.50

Selected `mean_max`. Metrics: {"accuracy": 1.0, "confusionMatrix": {"fn": 0, "fp": 0, "tn": 5, "tp": 5}, "f1": 1.0, "notSwingRecall": 1.0, "swingPrecision": 1.0, "swingRecall": 1.0, "threshold": 0.5}.

## Baselines

Always NOT_SWING: {"accuracy": 0.5, "confusionMatrix": {"fn": 5, "fp": 0, "tn": 5, "tp": 0}, "f1": 0.0, "notSwingRecall": 1.0, "swingPrecision": 0.0, "swingRecall": 0.0, "threshold": 0.5}.
Motion-score only: {"selection": "Threshold selected using training candidates only (maximum train F1, then recall)", "threshold": 0.6498, "train": {"accuracy": 0.7704918032786885, "confusionMatrix": {"fn": 3, "fp": 11, "tn": 28, "tp": 19}, "f1": 0.7307692307692307, "notSwingRecall": 0.717948717948718, "swingPrecision": 0.6333333333333333, "swingRecall": 0.8636363636363636, "threshold": 0.6498}, "validation": {"accuracy": 0.6, "confusionMatrix": {"fn": 2, "fp": 2, "tn": 3, "tp": 3}, "f1": 0.6, "notSwingRecall": 0.6, "swingPrecision": 0.6, "swingRecall": 0.6, "threshold": 0.6498}}.

## Threshold analysis

| Threshold | SWING recall | SWING precision | NOT_SWING recall | Accuracy | F1 |
|---:|---:|---:|---:|---:|---:|
| 0.30 | 1.000 | 0.833 | 0.800 | 0.900 | 0.909 |
| 0.40 | 1.000 | 0.833 | 0.800 | 0.900 | 0.909 |
| 0.50 | 1.000 | 1.000 | 1.000 | 1.000 | 1.000 |
| 0.60 | 0.800 | 1.000 | 1.000 | 0.900 | 0.889 |
| 0.70 | 0.800 | 1.000 | 1.000 | 0.900 | 0.889 |

## Errors at 0.50

False positives: 0; false negatives: 0.

## Overfitting and recommendation

Clear overfitting tendency: training loss is near zero while validation loss is materially higher; perfect validation accuracy is based on only 10 candidates.
Best-checkpoint train/validation loss: 0.018997 / 0.186953.
The held-out set contains only 10 candidates from 5 capture groups. Treat all metrics as preliminary and inspect every prediction before deciding on integration.
**Recommendation: COLLECT_MORE_DATA: do not integrate v1 yet. The visual model clearly beats both baselines, but validation has only 10 candidates from 5 capture groups and two probabilities are close to the 0.50 boundary. Expand golfer, range, lighting, clothing, camera-position, and hard-negative coverage, then rerun the unchanged grouped protocol.**

## ONNX and inference

Checkpoint size: 4435937 bytes. Mean CPU candidate inference on this laptop: 48.1 ms. ONNX: {"reason": "onnx Python package is not installed", "status": "not_exported"}.

See `predictions.json`, `metrics.json`, `threshold_analysis.json`, `confusion_matrix.png`, and `learning_curves.png` for complete machine-readable results.
