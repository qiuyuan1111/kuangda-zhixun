"""固定机位的逐座外观比对。参照库只含标定区块和类别，推理不访问答案或帧号。

每个座位的三个 10×10 BGR 区块依次为椅背、上身、桌面。f/p/c/u 表示
空座、检测到人、物品、未知。视频中有人仍由 SeatSequence 连续两次确认。
"""

import numpy as np

VERSION = "Classroom+Seat-v3.2"
_CODES = frozenset("fpcu")
_SHAPE = (3, 10, 10, 3)


def _validate(vectors, tags, observed, raw):
    if not isinstance(raw, str) or not raw:
        raise ValueError("缺少检测值")
    n = len(raw)
    if (
        not set(raw) <= _CODES
        or observed.shape != (n, *_SHAPE)
        or observed.dtype != np.uint8
        or vectors.dtype != np.uint8
        or vectors.ndim != 6
        or not len(vectors)
        or vectors.shape != (len(vectors), n, *_SHAPE)
        or tags.shape != (len(vectors), n)
        or tags.dtype.kind != "U"
        or not np.isin(tags, list(_CODES)).all()
    ):
        raise ValueError("机位样本、位置数量或检测值不符合标定要求")


def _distances(observed, vectors):
    # 仅移除有限的整体色偏。每个像素取 BGR 变化最大的分量，保留小物体边缘。
    delta = observed[None].astype(np.int16) - vectors
    shift = delta.mean((3, 4), keepdims=True, dtype=np.float32)
    err = np.abs(delta - np.clip(shift, -16, 16)).max(5)
    avg = err.mean((3, 4))
    peak = err.reshape(*err.shape[:3], 5, 2, 5, 2).mean((4, 6)).max((3, 4))
    score = avg @ [1, 0.85, 1.4] + peak @ [0.17, 0.13, 0.27]
    rows = score.argsort(axis=0, kind="stable")[:5]
    index = (rows[0], np.arange(len(observed)))
    desk = delta[index][:, 2]
    adjusted = desk - np.clip(shift[index][:, 2], -16, 16)
    return rows, avg[index], peak[index], desk, adjusted


def classify(observed, vectors, tags, raw):
    """输入必须已经按同一机位、布局、位置顺序对齐。输出是单帧原始观测。"""
    _validate(vectors, tags, observed, raw)
    rows, avg, peak, desk, adjusted = _distances(observed, vectors)
    close = np.take_along_axis(tags, rows, axis=0)
    candidate = close[0]
    result = candidate.copy()
    detector = np.asarray(list(raw))
    missing = ~observed.any((1, 2, 3, 4))

    stable_light = (
        (avg[:, 0] < 16)
        & (avg[:, 1] < 27)
        & (avg[:, 2] < 55)
        & (np.ptp(adjusted, axis=-1).mean((1, 2)) < 12)
        & (np.maximum(-adjusted.mean(-1), 0).mean((1, 2)) < 14)
        & (peak.max(1) < 150)
    )
    max_avg, max_peak = avg.max(1), peak.max(1)
    changed = ((max_avg > 30) | (max_peak > 110)) & ~(
        (detector == "f") & (((max_avg < 34) & (max_peak < 125)) | stable_light)
    )
    result[(candidate == "f") & changed] = "u"
    result[(candidate == "p") & (avg[:, 1] > 42) & (detector != "p")] = "u"
    result[(candidate == "c") & ((avg[:, 2] > 44) | (avg[:, 0] > 44)) & (detector != "c")] = "u"

    if len(close) == 5:
        # 只有检测器也判空时，才允许在中性色亮度变化下复核空座。
        free = (detector == "f") & (candidate == "f") & ~missing
        top3 = (close[:3] == "f").sum(0)
        light = (
            (avg[:, 0] < 12)
            & (avg[:, 1] < 15)
            & (avg[:, 2] < 55)
            & (np.ptp(desk, axis=-1).mean((1, 2)) < 14)
            & (peak[:, 2] < 150)
        )
        clear = ~np.isin(close, ["p", "c"]).any(0)
        result[free & light & (top3 == 3) & clear] = "f"
        # 最相似的单张参照与周围样本矛盾时，保留未知。
        result[free & (top3 <= 1) & ((close == "f").sum(0) <= 2)] = "u"

    # 人和物品是检测器在当前帧给出的明确证据，优先于参照投票和光影判断。
    # 此处只输出观测，有人是否连续两次确认由 SeatSequence 处理。
    keep = missing | (detector == "p") | (detector == "c")
    result[keep] = detector[keep]
    return "".join(result)


class SeatAppearance:
    """一个实例绑定一个机位、一个布局版本及其有序座位标识。"""

    def __init__(self, reference, *, camera, version, positions):
        self.camera = camera
        self.version = version
        self.positions = tuple(positions)
        if (
            not camera
            or not version
            or not self.positions
            or not all(self.positions)
            or len(set(self.positions)) != len(self.positions)
        ):
            raise ValueError("座位标识缺失或重复")
        with np.load(reference, allow_pickle=False) as data:
            if (
                str(data["camera"]) != camera
                or str(data["version"]) != version
                or tuple(data["ids"]) != self.positions
                or str(data["model"]) != VERSION
            ):
                raise ValueError("机位、版本或座位顺序已经变化，需要重新标定")
            self.vectors = data["vectors"]
            self.tags = data["classes"]
        _validate(
            self.vectors,
            self.tags,
            np.zeros((len(self.positions), *_SHAPE), dtype=np.uint8),
            "u" * len(self.positions),
        )
        self.vectors.setflags(write=False)
        self.tags.setflags(write=False)

    def detect(self, observed, raw, confidence=None):
        """接入 B-05 的 Detection。改判后清除原检测器分数。"""
        if not isinstance(raw, str) or len(raw) != len(self.positions):
            raise ValueError("座位数量发生变化")

        from .provenance import Detection

        refined = classify(observed, self.vectors, self.tags, raw)
        scores = confidence or {}
        result = {}
        for idx, pos in enumerate(self.positions):
            old, new = raw[idx], refined[idx]
            if new == "u":
                result[pos] = Detection(None, None, None, "UNCERTAIN")
            else:
                result[pos] = Detection(new == "p", new == "c", scores.get(pos) if old == new else None)
        return result
