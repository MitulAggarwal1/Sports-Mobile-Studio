# Android fixture parity

A historical run on a Huawei VOG-L29 (Android API 29) compared five held-out ten-frame candidates against Python references. The device decoded the frames, resized and centre-cropped RGB, normalised the channel planes and ran ONNX inference. All five input tensor hashes matched. Every class agreed, including the missed practice swing. Maximum absolute probability difference was 0.00000126722. These five selected candidates came from the validation set. They measure deployment fidelity on one handset. [Aggregate device record](android_validation/validation_summary.json) · [Fixture generator](make_android_fixtures.py) · [Scoring and export results](runs/v2/README.md)

The device test remains in the debug instrumentation suite. Its original weights and recoverable pixel/tensor fixtures are private. The public host tests exercise preprocessing, geometry, threshold semantics and synthetic ONNX inference separately.
