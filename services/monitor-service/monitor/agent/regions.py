"""Use the original seat patches only when an independent chart matches this layout."""

import csv
import io


def read_chart(raw):
    if not raw:
        return {}
    rows = csv.DictReader(io.StringIO(raw.decode("utf-8-sig")))
    chart = {}
    for row in rows:
        template = row["教室"], int(row["测试布局版本"])
        loc = int(row["面向讲台排号"]), int(row["面向讲台列号"])
        entries = chart.setdefault(template, {})
        if loc in entries or not row["B标定位置"]:
            raise ValueError("逐座对照表重复或缺少标定编号")
        entries[loc] = row["B标定位置"]
    return chart


def regions(channel, original, binding, chart, view):
    """A patch is usable only if its first plane reproduces the known anchor convention."""
    import numpy as np

    table = chart.get((original.room_id, original.layout_version))
    if not table or original.layout_version != channel.version:
        return {}
    if set(table) != set(channel.positions.values()) or set(table.values()) != set(view.keys):
        return {}
    if len(set(table.values())) != len(table):
        return {}
    expected = {p: table[loc] for p, loc in channel.positions.items()}
    if any(key and key != expected[p] for p, key in binding.positions.items()):
        return {}
    d = view.data
    patch = d["patch_map"].reshape(-1, 3, 400, 2)[:, 0]
    centers = patch.mean(axis=1)
    rows = d["rows"]
    used = rows[rows >= 0]
    if len(set(used)) != len(used) or any(used >= len(centers)):
        return {}
    known = view.located & (rows >= 0)
    if known.sum() < 3 or not np.allclose(centers[rows[known]], d["anchors"][known], atol=0.01, rtol=0):
        return {}
    recovered = {}
    for pos, key in expected.items():
        if binding.positions[pos] is not None:
            continue
        i = view.keys.index(key)
        r = rows[i]
        ids = np.flatnonzero(d["indices"] == i)
        if view.located[i] or r < 0 or len(ids) != 1:
            continue
        points = patch[r]
        if (
            not np.isfinite(points).all()
            or (points < 0).any()
            or (points >= [1920, 1080]).any()
            or (np.ptp(points, axis=0) < 1).any()
            or (np.linalg.norm(centers - centers[r], axis=1) < 1).sum() != 1
            or not np.isfinite(d["centers"][ids[0]]).all()
            or not d["width"][ids[0]] > 0
        ):
            continue
        # Only this assistant's in-memory view. Never rewrite the raw NPZ or A layout.
        view.data["anchors"][i] = centers[r]
        view.located[i] = True
        recovered[pos] = key
    return recovered
