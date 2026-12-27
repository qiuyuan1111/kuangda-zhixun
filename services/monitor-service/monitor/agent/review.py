"""Independent, higher magnification check of the chosen seat, without modifying state."""

import base64

from ..streaming import STEP
from .evidence import Channel, Evidence

EVIDENCE = {"p": "PERSON", "c": "ITEM", "u": "AMBIGUOUS", "f": "NO_HIT"}


def opinion(points):
    """Require a positive, repeated hit at the requested frame. Absence is not proof of vacancy."""
    focus = next(p for p in points if p["target"])
    labels = [p["hit"] for p in points]
    hit = focus["hit"]
    if "PERSON" in labels and "ITEM" in labels:
        return "CONFLICT"
    if hit in ("PERSON", "ITEM") and labels.count(hit) >= 2:
        return hit
    return "INSUFFICIENT"


def recover(path, frame):
    import cv2

    cap = cv2.VideoCapture(str(path), cv2.CAP_FFMPEG, [cv2.CAP_PROP_N_THREADS, 2])
    try:
        if not cap.isOpened():
            raise OSError("录像不可用")
        target = frame.number * STEP
        if target and not cap.set(cv2.CAP_PROP_POS_MSEC, target - 300):
            raise OSError("录像无法定位")
        while cap.grab():
            at = round(cap.get(cv2.CAP_PROP_POS_MSEC))
            if at < target:
                continue
            ok, image = cap.retrieve()
            if (
                ok
                and at == frame.media_ms
                and round(cap.get(cv2.CAP_PROP_POS_FRAMES)) - 1 == frame.sequence
            ):
                return image
            break
        raise ValueError("无法核对采样点")
    finally:
        cap.release()


class Reviewer:
    def __init__(self, evidence: Evidence, channels: list[Channel]):
        self.evidence = evidence
        self.channels = {c.ref: c for c in channels}

    def run(self, ref, position, number):
        c = self.channels[ref]
        b = self.evidence.plan.media[ref]
        key = b.positions[position] or c.regions.get(position)
        if not key or position not in c.positions:
            raise ValueError("座位没有可靠的画面映射，请先核对标定")
        frames = [f for f in c.frames if abs(f.number - number) <= 1]
        if not any(f.number == number for f in frames):
            raise ValueError("本次回放未采到该时点")
        if ref in self.evidence.views:
            self.evidence.worker.checked(f"videos/{ref}.mp4")
        points = [
            dict(self._point(ref, position, key, f.number), target=f.number == number) for f in frames
        ]
        return {"points": points, "opinion": opinion(points)}

    def _point(self, ref, pos, key, number):
        import cv2
        import numpy as np

        from ..vision import ITEMS

        ev = self.evidence
        path, view = ev.prepare(ref)
        channel = self.channels[ref]
        if pos in channel.regions and ev.recovered[ref].get(pos) != key:
            raise ValueError("画面与区域标定不匹配")
        frame = next(f for f in channel.frames if f.number == number)
        image = recover(path, frame)
        matrix = view._register(image)
        idx = view.keys.index(key)
        if matrix is None or not view.located[idx]:
            raise ValueError("画面与座位未对齐，不提供错位的局部图")
        d = view.data
        ids = np.where(d["indices"] == idx)[0]
        anchor = d["anchors"][idx]
        center = d["centers"][ids[0]] if len(ids) else anchor
        width = float(d["width"][ids[0]]) if len(ids) else 48
        inv = cv2.invertAffineTransform(matrix)
        x, y = np.rint(inv @ np.append((center + anchor) / 2, 1)).astype(int)
        h, w = image.shape[:2]
        if not (0 <= x < w and 0 <= y < h):
            raise ValueError("标定超出画面")
        # Re-run both detectors on a local context, then map every positive hit
        # to the original calibrated grid. Never assign all visible neighbours here.
        half = max(150, min(384, int(5 * width)))
        left, top = max(0, x - half), max(0, y - half)
        area = image[top : y + half, left : x + half]
        detector = ev.worker._detector
        hits = []
        for net, classes in ((0, ITEMS), (0 if view.small else 1, (0,))):
            for (a, b, r, t), label, score in detector._predict(area, net, classes, 800, 0.28):
                hits.append(([a + left, b + top, r + left, t + top], label, score))
        codes, scores = view._evidence(hits, matrix)
        # Only the local admin sees a small region. This JPEG is never a model argument.
        radius = max(46, min(144, round(1.18 * width)))
        x0, y0 = max(0, x - radius), max(0, y - radius)
        roi = image[y0 : y + radius, x0 : x + radius].copy()
        point = (int(x - x0), int(y - y0))
        cv2.circle(roi, point, max(12, int(width * 0.49)), (40, 209, 255), 1, cv2.LINE_AA)
        ok, data = cv2.imencode(".jpg", roi, [cv2.IMWRITE_JPEG_QUALITY, 90])
        if not ok:
            raise ValueError("局部图生成失败")
        return {
            "number": number,
            "mediaMs": frame.media_ms,
            "before": frame.seats[pos].state,
            "hit": EVIDENCE[codes[idx]],
            "score": round(scores[idx], 3) if idx in scores else None,
            "jpeg": base64.b64encode(data).decode("ascii"),
        }
