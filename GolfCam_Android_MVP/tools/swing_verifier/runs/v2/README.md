# GolfCam Swing Verifier v1 experiment

## Scope

Candidate-level SWING vs NOT_SWING only. Ten ordered Face-On frames form one example.
No Android integration or changes to detector, ball logic, labels, or split membership.

## Integrity

Status: **pass**. 182 candidates and 1820 verified frame references.
Train: 149 candidates / 23 capture groups / {'NOT_SWING': 95, 'SWING': 54}.
Validation: 33 candidates / 6 capture groups / {'NOT_SWING': 20, 'SWING': 13}.

## Architecture and variants

Frozen torchvision MobileNetV3-Small IMAGENET1K_V1 pretrained at 160 px. Compared exactly mean pooling and mean+max pooling with the same 128-unit head.

- `mean`: train accuracy 0.980, validation accuracy 0.909, validation F1 0.889, epochs 24.
- `mean_max`: train accuracy 1.000, validation accuracy 0.970, validation F1 0.960, epochs 30.

## Selected validation result at 0.50

Selected `mean_max`. Metrics: {"accuracy": 0.9696969696969697, "confusionMatrix": {"fn": 1, "fp": 0, "tn": 20, "tp": 12}, "f1": 0.9600000000000001, "notSwingRecall": 1.0, "swingPrecision": 1.0, "swingRecall": 0.9230769230769231, "threshold": 0.5}.

## Baselines

Always NOT_SWING: {"accuracy": 0.6060606060606061, "confusionMatrix": {"fn": 13, "fp": 0, "tn": 20, "tp": 0}, "f1": 0.0, "notSwingRecall": 1.0, "swingPrecision": 0.0, "swingRecall": 0.0, "threshold": 0.5}.
Motion-score only: {"selection": "Threshold selected using training candidates only (maximum train F1, then recall)", "threshold": 0.3843, "train": {"accuracy": 0.6241610738255033, "confusionMatrix": {"fn": 4, "fp": 52, "tn": 43, "tp": 50}, "f1": 0.6410256410256411, "notSwingRecall": 0.45263157894736844, "swingPrecision": 0.49019607843137253, "swingRecall": 0.9259259259259259, "threshold": 0.3843}, "validation": {"accuracy": 0.7878787878787878, "confusionMatrix": {"fn": 2, "fp": 5, "tn": 15, "tp": 11}, "f1": 0.7586206896551724, "notSwingRecall": 0.75, "swingPrecision": 0.6875, "swingRecall": 0.8461538461538461, "threshold": 0.3843}}.

## Threshold analysis

| Threshold | SWING recall | SWING precision | NOT_SWING recall | Accuracy | F1 |
|---:|---:|---:|---:|---:|---:|
| 0.30 | 0.923 | 0.857 | 0.900 | 0.909 | 0.889 |
| 0.40 | 0.923 | 0.923 | 0.950 | 0.939 | 0.923 |
| 0.50 | 0.923 | 1.000 | 1.000 | 0.970 | 0.960 |
| 0.60 | 0.923 | 1.000 | 1.000 | 0.970 | 0.960 |
| 0.70 | 0.923 | 1.000 | 1.000 | 0.970 | 0.960 |

## Errors at 0.50

False positives: 0; false negatives: 1.
- One practice swing was classified as a non-swing. Identifying session details are withheld.

## Overfitting and recommendation

Clear overfitting tendency: training loss is near zero while validation loss is materially higher; perfect validation accuracy is based on only 10 candidates.
Best-checkpoint train/validation loss: 0.020864 / 0.157324.
The held-out set contains only 10 candidates from 5 capture groups. Treat all metrics as preliminary and inspect every prediction before deciding on integration.
**Recommendation: COLLECT_MORE_DATA: do not integrate v1 yet. The visual model clearly beats both baselines, but validation has only 10 candidates from 5 capture groups and two probabilities are close to the 0.50 boundary. Expand golfer, range, lighting, clothing, camera-position, and hard-negative coverage, then rerun the unchanged grouped protocol.**

## ONNX and inference

Checkpoint size: 4435937 bytes. Mean CPU candidate inference on this laptop: 62.7 ms. ONNX: {"reason": "onnx Python package is not installed", "status": "not_exported"}.

See `predictions.json`, `metrics.json`, `threshold_analysis.json`, `confusion_matrix.png`, and `learning_curves.png` for complete machine-readable results.
