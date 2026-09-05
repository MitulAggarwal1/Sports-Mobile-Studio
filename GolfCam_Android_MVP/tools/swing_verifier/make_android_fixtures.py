"""Create debug-only v2 fixtures from unchanged held-out JPEGs and frozen ONNX."""
import gzip
import hashlib
import json
from pathlib import Path
import shutil

import numpy as np
from PIL import Image

from export_onnx import cpu_session, swing_probability
from train import transforms, set_deterministic


def main():
    root = Path(__file__).resolve().parents[2]
    destination = root / "app/src/debug/assets/verifier_v2_fixtures"
    destination.mkdir(parents=True, exist_ok=True)
    manifest = json.loads((root / "training-manifest.json").read_text())
    predictions = json.loads((root / "tools/swing_verifier/runs/v2/predictions.json").read_text())
    by_id = {s["candidateId"]: s for s in manifest["validation"]}
    chosen = [max((p for p in predictions if p["humanLabel"] == label), key=lambda p: p["swingProbability"] if label != "NOT_A_SWING" else -p["swingProbability"]) for label in ("REAL_SWING", "PRACTICE_SWING", "NOT_A_SWING")]
    chosen += [min(predictions, key=lambda p: abs(p["swingProbability"] - .5)),
               next(p for p in predictions if not p["correct"])]
    set_deterministic(20260905, 1)
    session = cpu_session(root / "tools/swing_verifier/runs/v2/swing_verifier_v2.onnx")
    fixtures = []
    for prediction in chosen:
        sample = by_id[prediction["candidateId"]]
        folder = destination / sample["candidateId"]
        folder.mkdir(exist_ok=True)
        tensors, geometries = [], []
        for index, relative in enumerate(sample["frameFiles"]):
            source = root / "swing-verifier-dataset" / relative
            shutil.copyfile(source, folder / source.name)
            with Image.open(source) as original:
                image = original.convert("RGB")
                w, h = image.size
                rw, rh = (176, int(176*h/w)) if w <= h else (int(176*w/h), 176)
                geometries.append(dict(decodedWidth=w, decodedHeight=h, resizedWidth=rw,
                    resizedHeight=rh, cropLeft=round((rw-160)/2), cropTop=round((rh-160)/2)))
                (folder / f"frame_{index:03d}.rgb.gz").write_bytes(gzip.compress(image.tobytes(), mtime=0))
                tensors.append(transforms(160)[0](image).numpy())
        tensor = np.stack(tensors)[None].astype("<f4")
        payload = tensor.tobytes()
        (folder / "tensor.f32.gz").write_bytes(gzip.compress(payload, mtime=0))
        flat = tensor.ravel()
        indices = sorted(set([0, 159, 160, 25599, 25600, 51200, len(flat)-1] + list(range(0,len(flat),7777))))
        first, last = sample["paddedStartSeconds"], sample["paddedEndSeconds"]
        fixtures.append(dict(candidateId=sample["candidateId"], humanLabel=sample["humanLabel"],
            paddedStart=first, paddedEnd=last, timestamps=[first + (last-first)/9*i for i in range(10)],
            geometries=geometries, tensorShape=list(tensor.shape), tensorSha256=hashlib.sha256(payload).hexdigest(),
            minimum=float(flat.min()), maximum=float(flat.max()), mean=float(flat.astype(np.float64).mean()),
            selected=[dict(index=i,value=float(flat[i])) for i in indices],
            swingProbability=swing_probability(float(session.run(None, {"frames":tensor})[0].item()))))
    (destination / "references.json").write_text(json.dumps(dict(schemaVersion=1, fixtures=fixtures), indent=2)+"\n")
    print(json.dumps([(f["candidateId"], f["humanLabel"], f["swingProbability"]) for f in fixtures],indent=2))


if __name__ == "__main__":
    main()
