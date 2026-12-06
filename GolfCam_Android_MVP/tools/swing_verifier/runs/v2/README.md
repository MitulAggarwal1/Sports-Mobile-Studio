# Swing Verifier v2 validation

**32 of 33 validation candidates were classified correctly at a threshold of 0.50.** The selected mean + max pooling head missed one practice swing. A candidate is one ordered sequence of ten face-on frames. Each sequence has a binary target of `SWING` (real or practice) or `NOT_SWING`.

## Split and model selection

| Split | Capture groups | Candidates | Swing | Non-swing |
| --- | ---: | ---: | ---: | ---: |
| Training | 23 | 149 | 54 | 95 |
| Validation | 6 | 33 | 13 | 20 |

All 1,820 frame references were verified. Capture groups and frame hashes are disjoint across splits. Both variants used a frozen ImageNet MobileNetV3-Small backbone, ten 160 × 160 RGB inputs and a 128-unit classification head. The selected head concatenates temporal mean and max to produce 1,152 features. There is no independent test split. [Integrity report](integrity_report.json) · [Training configuration](training_config.json)

| Method | Validation correct | Swing F1 |
| --- | ---: | ---: |
| Always non-swing | 20/33 | 0.000 |
| Motion-score threshold selected on training data (0.3843) | 26/33 | 0.759 |
| Frozen visual features, mean | 30/33 | 0.889 |
| Frozen visual features, mean + max | 32/33 | 0.960 |

The mean-only run trained for 24 epochs and reached 0.980 training accuracy. The mean + max run trained for 30 and reached 1.000. Its selected checkpoint's training and validation losses were 0.020864 and 0.157324. The small six-group validation set was used to compare heads and checkpoints. It cannot establish performance on new golfers, venues or sessions. [Run metrics](metrics.json) · [Learning curves](learning_curves.png)

## Errors and threshold sensitivity

| Human label | Predicted swing | Predicted non-swing |
| --- | ---: | ---: |
| Swing | 12 | 1 |
| Non-swing | 0 | 20 |

Swing precision was 1.000, recall 0.923 and F1 0.960 at 0.50. The missed practice swing scored approximately 0.182. Lowering the threshold to 0.30 introduced two false positives while leaving the false negative. [Per-candidate predictions](predictions.json) · [Confusion matrix](confusion_matrix.json)

| Threshold | False positives | False negatives | Correct | Swing F1 |
| ---: | ---: | ---: | ---: | ---: |
| 0.30 | 2 | 1 | 30/33 | 0.889 |
| 0.40 | 1 | 1 | 31/33 | 0.923 |
| 0.50 | 0 | 1 | 32/33 | 0.960 |
| 0.60 | 0 | 1 | 32/33 | 0.960 |
| 0.70 | 0 | 1 | 32/33 | 0.960 |

The deployment threshold is fixed at 0.50. A prospective test needs later captures and human labels assigned independently of the prediction. [Threshold sweep](threshold_analysis.csv)

## Export and Android checks

The training-time report recorded that ONNX export was unavailable in that environment. A subsequent export produced an opset-17 graph with input `frames` of shape `[1,10,3,160,160]` and one logit. On the same 33 validation candidates, ONNX Runtime and PyTorch agreed on all classes. The maximum absolute probability difference was 9.3583 × 10⁻⁶. The checkpoint is 4,435,937 bytes. The training run reported 62.7 ms mean CPU inference per candidate on its host. This is a host benchmark. [Export report](onnx_export_report.json) · [Paired probabilities](onnx_parity_predictions.json)

The physical Android report covers five selected fixtures on a Huawei VOG-L29, API 29. Full input tensor hashes matched and the maximum absolute probability difference was 1.2672 × 10⁻⁶. The handset reproduced the same false negative. Advisory inference and fixtures are in the Android debug source set. [Physical device records](../../android_validation/device_parity_report.json) · [Fixture methodology](../../ANDROID_V2_VALIDATION.md)

**Reading the original artifacts.** The training report generator reused v1 wording about ten validation candidates and the initial ONNX status. The tables here use the v2 predictions, numeric metrics and later export/device records. The original experiment outputs remain available for inspection. [v1 comparison](../v1/README.md) · [ML results across the project](../../../../../docs/ml-results.md)
