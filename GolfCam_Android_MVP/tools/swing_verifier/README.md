# Train and inspect the swing verifier

Run these commands from `GolfCam_Android_MVP`. The public suite was exercised with Python 3.12 with PyTorch 2.7.1, torchvision 0.22.1, ONNX 1.17.0, ONNX Runtime 1.22.0, NumPy, Pillow, matplotlib and pytest. The historical CPU export used those four framework versions.

```sh
python -m pytest -q -rs tools/swing_verifier
```

For a new experiment, supply your own consented export with candidate metadata and ten ordered face-on frames per candidate. Replace the example paths below with private working locations outside the checkout. The initial training run fetches torchvision's ImageNet weights unless already cached. Review their terms before using or redistributing the resulting model.

```sh
python tools/swing_verifier/prepare_manifest.py /private/dataset/metadata.json --output /private/train-manifest.json
python tools/swing_verifier/train.py --manifest /private/train-manifest.json --dataset /private/dataset --output /private/run
```

The frozen export utility enforces an input of shape `[1,10,3,160,160]`, a single logit, 33 validation candidates and the historical confusion matrix. A new training run needs its own validation contract, model identity and device parity check before deployment. A randomly initialised checkpoint exercises export and inference in the public tests. It carries no trained predictions. [Training implementation](train.py) · [Preprocessing and integrity checks](verifier_data.py) · [Frozen export contract](export_onnx.py) · [v2 results](runs/v2/README.md)
