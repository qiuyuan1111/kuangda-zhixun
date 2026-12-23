"""CPU inference for private, calibrated classroom recordings. No frame leaves this process."""

from collections import defaultdict

import cv2
import numpy as np

from .appearance import classify
from .provenance import Detection

ITEMS = (24, 25, 26, 28, 39, 41, 63, 67, 73)


def _prepare(image, width):
    h, w = image.shape[:2]
    scale = width / max(w, h)
    h, w = round(h * scale), round(w * scale)
    dx, dy = (-w % 32) // 2, (-h % 32) // 2
    padded = cv2.copyMakeBorder(
        cv2.resize(image, (w, h)),
        dy,
        (-h % 32) - dy,
        dx,
        (-w % 32) - dx,
        cv2.BORDER_CONSTANT,
        value=(114, 114, 114),
    )
    return cv2.dnn.blobFromImage(padded, 1 / 255, swapRB=True), scale, dx, dy


def _keep(hits, threshold):
    for label in sorted({c for _, c, _ in hits}):
        rows = [hit for hit in hits if hit[1] == label]
        boxes = [[x, y, r - x, b - y] for (x, y, r, b), _, _ in rows]
        indices = cv2.dnn.NMSBoxes(boxes, [q[2] for q in rows], 0.20, threshold)
        for i in np.asarray(indices).ravel():
            yield rows[i]


class Detector:
    """One pair of sessions per process, independent of the number of videos."""

    def __init__(self, general, person, threads=2):
        import onnxruntime as ort

        if not 1 <= threads <= 8:
            raise ValueError("invalid CPU thread count")
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = threads
        opts.inter_op_num_threads = 1
        opts.add_session_config_entry("session.intra_op.allow_spinning", "0")
        self.nets = [
            ort.InferenceSession(str(path), opts, providers=["CPUExecutionProvider"])
            for path in (general, person)
        ]

    def _predict(self, image, net, allowed, width=1280, cutoff=0.23):
        blob, scale, dx, dy = _prepare(image, width)
        session = self.nets[net]
        pred = session.run(None, {session.get_inputs()[0].name: blob})[0][0].T
        if (
            pred.ndim != 2
            or pred.shape[1] != (5 if net else 84)
            or not len(pred)
            or not np.isfinite(pred).all()
        ):
            raise ValueError("invalid model output")
        labels = pred[:, 4:].argmax(axis=1)
        scores = pred[np.arange(len(labels)), labels + 4]
        rows = []
        for i in np.flatnonzero((scores >= cutoff) & np.isin(labels, allowed)):
            x, y, w, h = map(float, pred[i, :4])
            x, y = x - dx, y - dy
            box = [
                max(0, (x - w / 2) / scale),
                max(0, (y - h / 2) / scale),
                min(image.shape[1], (x + w / 2) / scale),
                min(image.shape[0], (y + h / 2) / scale),
            ]
            if box[2] > box[0] and box[3] > box[1]:
                rows.append((box, int(labels[i]), float(scores[i])))
        return list(_keep(rows, 0.57 if width == 1280 else 0.5))

    def detect(self, image, small):
        hits = self._predict(image, 0, (0, *ITEMS) if small else ITEMS)
        if not small:
            hits.extend(self._predict(image, 1, (0,)))
        # Small objects near the back of the room need a second pass at a finer scale.
        for x, y in ((0, 0), (896, 0), (0, 440), (896, 440)):
            for (left, t, r, b), label, score in self._predict(
                image[y : y + 640, x : x + 1024], 0, ITEMS, 800, 0.21
            ):
                if 4 < left < r < 1020 and 4 < t < b < 636:
                    hits.append(([left + x, t + y, r + x, b + y], label, score))
        return list(_keep(hits, 0.58))


def _box(bounds, matrix):
    x, y, r, b = bounds
    corners = cv2.transform(np.float32([[(x, y), (r, y), (r, b), (x, b)]]), matrix)[0]
    return (*corners.min(axis=0), *corners.max(axis=0))


class CalibratedView:
    def __init__(self, path, camera, version, small):
        with np.load(path, allow_pickle=False) as params:
            if str(params["camera"]) != camera or str(params["calibration"]) != version:
                raise ValueError("wrong camera or calibration")
            self.data = {
                k: params[k]
                for k in (
                    "anchors",
                    "indices",
                    "centers",
                    "inverse",
                    "width",
                    "points",
                    "descriptors",
                    "patch_map",
                    "rows",
                    "vectors",
                    "classes",
                )
            }
            self.keys = tuple(map(str, params["keys"]))
        if (
            not self.keys
            or len(self.keys) != len(set(self.keys))
            or len(self.keys) != len(self.data["anchors"])
        ):
            raise ValueError("duplicate or missing seats")
        self.small = small
        self.orb = cv2.ORB_create(nfeatures=2700)
        self.match = cv2.BFMatcher(cv2.NORM_HAMMING)
        self.located = (self.data["anchors"] >= 0).all(axis=1)

    def _register(self, im):
        gray = cv2.cvtColor(cv2.resize(im, (960, 540), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY)
        mask = np.full(gray.shape, 255, np.uint8)
        mask[:62, :500] = 0
        mask[465:, :] = 0
        keys, des = self.orb.detectAndCompute(gray, mask)
        if des is None or len(des) < 30:
            return None
        pairs = self.match.knnMatch(des, self.data["descriptors"], k=2)
        matches = [p[0] for p in pairs if len(p) == 2 and p[0].distance < 0.74 * p[1].distance]
        if len(matches) < 30:
            return None
        src = np.float32([keys[m.queryIdx].pt for m in matches])
        dst = self.data["points"][[m.trainIdx for m in matches]]
        mat, flags = cv2.estimateAffinePartial2D(src, dst, method=cv2.RANSAC, ransacReprojThreshold=2.0)
        if mat is None:
            return None
        valid = flags.ravel().astype(bool)
        if valid.sum() < 30 or valid.mean() < 0.38 or (np.ptp(src[valid], axis=0) < [210, 100]).any():
            return None
        if abs(mat[0, 0] - 1) > 0.022 or abs(mat[1, 0]) > 0.021 or np.linalg.norm(mat[:, 2]) > 20:
            return None
        mat[:, 2] *= 2
        return mat.astype(np.float32)

    def _evidence(self, hits, matrix):
        d = self.data
        votes = defaultdict(list)
        codes, scores = {}, {}
        for bounds, label, score in hits:
            left, t, r, b = _box(bounds, matrix)
            if label:
                dist = np.linalg.norm(d["anchors"] - [(left + r) / 2, b], axis=1)
                dist[~self.located] = np.inf
                best, nxt = np.argsort(dist)[:2]
                if dist[best] > 95:
                    continue
                if dist[nxt] - dist[best] < 10:
                    codes.setdefault(best, "u")
                    codes.setdefault(nxt, "u")
                else:
                    codes[best] = "c"
                    scores[best] = max(score, scores.get(best, 0))
                continue
            head = np.array([(left + r) / 2, t + min(0.22 * (b - t), 0.21 * (r - left))])
            dist = np.linalg.norm(np.einsum("nij,nj->ni", d["inverse"], head - d["centers"]), axis=1)
            best, nxt = np.argsort(dist)[:2]
            if dist[best] > 0.86 or b - t > 4.6 * d["width"][best]:
                continue
            idx = d["indices"][best]
            codes.setdefault(idx, "u")
            if dist[nxt] <= min(0.95, dist[best] + 0.30):
                codes.setdefault(d["indices"][nxt], "u")
            if dist[best] <= 0.65 and dist[nxt] - dist[best] >= 0.16:
                votes[idx].append((dist[best], score))
        for idx, choices in votes.items():
            choices.sort()
            if len(choices) == 1 or choices[1][0] - choices[0][0] >= 0.13:
                codes[idx], scores[idx] = "p", choices[0][1]
        raw = "".join(codes.get(i, "f" if ok else "u") for i, ok in enumerate(self.located))
        return raw, scores

    def observe(self, image, detector):
        if image is None or image.shape[:2] != (1080, 1920):
            raise ValueError("video does not match calibrated frame size")
        mat = self._register(image)
        if mat is None:
            return dict.fromkeys(self.keys, Detection(None, None, None, "REGISTRATION_FAILED"))
        raw, scores = self._evidence(detector.detect(image, self.small), mat)
        d = self.data
        lookup = cv2.transform(d["patch_map"], cv2.invertAffineTransform(mat))
        patches = cv2.remap(image, lookup, None, cv2.INTER_LINEAR)
        compressed = cv2.resize(patches, None, fx=0.5, fy=0.5, interpolation=cv2.INTER_AREA).reshape(
            -1, 3, 10, 10, 3
        )
        features = np.zeros((len(self.keys), 3, 10, 10, 3), np.uint8)
        valid = d["rows"] >= 0
        features[valid] = compressed[d["rows"][valid]]
        result = classify(features, d["vectors"], d["classes"], raw)
        observations = {}
        for i, (key, code) in enumerate(zip(self.keys, result, strict=True)):
            if not self.located[i]:
                observations[key] = Detection(None, None, None, "NO_ANCHOR")
            elif code == "u":
                observations[key] = Detection(None, None, None, "UNCERTAIN")
            else:
                observations[key] = Detection(
                    code == "p", code == "c", scores.get(i) if code == raw[i] else None
                )
        return observations
