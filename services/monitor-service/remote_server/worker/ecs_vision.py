"""Private ECS worker. The only input values are whitelisted clip IDs and sample ordinals."""

import hashlib
import json
import os
import platform
import sys
import time
import traceback
from datetime import UTC, datetime
from pathlib import Path

release = "ab-4c6fb1431bd3ec"


class SampleCache:
    """One immutable set of clips, bindings and models per worker. Never store image buffers."""

    def __init__(self):
        self._points = {}

    def has(self, ref, n):
        return (ref, n) in self._points

    def resolve(self, ref, n, ms, seq, im, compute):
        # At most 10 * 20 validated points. A new decode is required even on a hit.
        key = ref, n
        signature = ms, seq, im.shape, hashlib.sha256(im).digest()
        entry = self._points.get(key)
        if entry is not None and entry[0] == signature:
            return json.loads(entry[1]), True
        result = compute()
        payload = json.dumps(result, allow_nan=False, separators=(",", ":")).encode()
        if len(payload) <= 20 * 1024 and (key in self._points or len(self._points) < 200):
            self._points[key] = signature, payload
        return result, False


class ClipWorker:
    """Only the inference thread accesses the detector, calibrated views and point cache."""

    def __init__(self, root, bindings):
        import cv2

        from monitor.replay import Manifest, ReplayWorker

        cv2.setNumThreads(1)
        self.raw = bindings.read_bytes()
        self.spec = spec = Manifest.model_validate_json(self.raw)
        assert set(spec.media) == {f"L{v:02d}" for v in range(1, 9)} | {"S01", "S02"}
        self.worker = worker = ReplayWorker(root, threads=3, testing=True)
        assert worker.manifest.modelVersion == spec.modelVersion
        assert all(worker.manifest.hashes.get(k) == v for k, v in spec.hashes.items())
        # Demo camera IDs differ from the physical cameras used for calibration.
        self.origin = origin = worker.manifest.media
        assert len({a.room_id for a in spec.media.values()}) == len(spec.media)
        assert len({a.camera_id for a in spec.media.values()}) == len(spec.media)
        assert all(
            (a.calibration, a.small) == (origin[ref].calibration, origin[ref].small)
            for ref, a in spec.media.items()
        )
        worker.manifest = spec
        self.checked = {}
        self.views = {}
        self.detector = None
        self.cache = SampleCache()

    def asset(self, name):
        if name not in self.checked:
            self.checked[name] = self.worker.checked(name)
        return self.checked[name]

    def observe(self, ref, im):
        from monitor.vision import CalibratedView, Detector

        binding = self.worker.binding(ref)
        slot = (self.origin[ref].camera_id, binding.calibration, binding.small)
        if slot not in self.views:
            self.views[slot] = CalibratedView(self.asset("models/" + slot[0] + ".npz"), *slot)
        view = self.views[slot]
        binding.validate_keys(view.keys)
        if self.detector is None:
            self.detector = Detector(
                self.asset("models/general.onnx"), self.asset("models/person.onnx"), 3
            )
        outputs = binding.project(view.observe(im, self.detector))
        seats = {
            pos: [
                bool(o.person) if o.person is not None else None,
                bool(o.item) if o.item is not None else None,
                float(o.confidence) if o.confidence is not None else None,
                o.reason,
            ]
            for pos, o in outputs.items()
        }
        return {"preview": preview_digest(im), "rows": seats}

    def warm_next(self, ref, n):
        # Only follow a sequential replay. Foreground reads must still decode and match the frame.
        if n >= 19 or self.cache.has(ref, n + 1) or (n and not self.cache.has(ref, n - 1)):
            return
        im, ms, seq = frame(self.asset("videos/" + ref + ".mp4"), n + 1)
        self.cache.resolve(ref, n + 1, ms, seq, im, lambda: self.observe(ref, im))

    def handle(self, inp):
        op = inp["op"]
        if op == "health":
            return {
                "site": "ECS",
                "platform": platform.system(),
                "clips": len(self.spec.media),
                "runtime": release,
                "digest": hashlib.sha256(self.raw).hexdigest(),
                "model": self.spec.modelVersion,
                "clock": time.time(),
            }
        ref = inp.get("ref")
        n = inp.get("n")
        if op != "infer" or ref not in self.spec.media or type(n) is not int or not 0 <= n < 20:
            raise ValueError
        started = time.perf_counter()
        im, ms, seq = frame(self.asset("videos/" + ref + ".mp4"), n)
        ts = datetime.now(UTC).isoformat(timespec="milliseconds")
        result, reused = self.cache.resolve(ref, n, ms, seq, im, lambda: self.observe(ref, im))
        return {
            "ref": ref,
            "n": n,
            "media": ms,
            "seq": seq,
            "captured": ts,
            "preview": result["preview"],
            "rows": result["rows"],
            "elapsed": round(1000 * (time.perf_counter() - started)),
            "model": self.spec.modelVersion,
            **({"reused": True} if reused else {}),
        }


def frame(path, n):
    import cv2

    from monitor.streaming import STEP

    cap = cv2.VideoCapture(str(path), cv2.CAP_FFMPEG, [cv2.CAP_PROP_N_THREADS, 2])
    try:
        if not cap.isOpened():
            raise OSError("capture")
        target = n * STEP
        if n and not cap.set(cv2.CAP_PROP_POS_MSEC, target - 300):
            raise OSError("seek")
        while cap.grab():
            ms = round(cap.get(cv2.CAP_PROP_POS_MSEC))
            if ms < target:
                continue
            ok, im = cap.retrieve()
            if not ok or ms >= target + STEP:
                raise OSError("sample")
            return im, ms, round(cap.get(cv2.CAP_PROP_POS_FRAMES)) - 1
        raise OSError("length")
    finally:
        cap.release()


def preview_digest(im):
    import cv2

    if im.shape[1] > 1000:
        im = cv2.resize(
            im, (1000, round(im.shape[0] * 1000 / im.shape[1])), interpolation=cv2.INTER_AREA
        )
    ok, jpg = cv2.imencode(".jpg", im, [cv2.IMWRITE_JPEG_QUALITY, 79])
    if not ok:
        raise OSError("encode")
    return hashlib.sha256(jpg.tobytes()).hexdigest()


def load():
    os.umask(0o077)
    here = Path(__file__).resolve().parent
    root = Path("/srv/seat-b")
    if platform.system() != "Linux" or os.geteuid() == 0 or here.parent != root:
        raise SystemExit("Requires the restricted Linux worker")
    sys.path.insert(0, str(root / release))
    return ClipWorker(root, here / "bindings.json")


def main():
    worker = load()
    for line in sys.stdin.buffer:
        if len(line) > 480:
            break
        try:
            result = worker.handle(json.loads(line))
            data = json.dumps({"ok": True, "result": result}, allow_nan=False, separators=(",", ":"))
        except Exception as exc:
            location = traceback.extract_tb(exc.__traceback__)[-1]
            error = type(exc).__name__ + "@" + Path(location.filename).name + "#" + str(location.lineno)
            data = json.dumps({"ok": False, "error": error})
        print(data, flush=True)


if __name__ == "__main__":
    main()
