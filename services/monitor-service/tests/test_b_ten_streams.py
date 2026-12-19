"""TN-B-004 检查 B 的离线运行记录。python tests/test_b_ten_streams.py <日志目录>

summary.json 包含 start、durationSec、physicalViews、mode、model、startOffsetsSec。
frames.jsonl 每行一个采样，逐座序列字符 f/p/c/u 依次表示可用、有人、物品、未知。
只检查记录是否自洽。实拍来源、机器配置、模型和时钟由验收人另行确认。
"""

import json
import math
from argparse import ArgumentParser
from datetime import datetime, timedelta
from pathlib import Path


def stamp(value):
    t = datetime.fromisoformat(value)
    if t.utcoffset() is None:
        raise ValueError("时间缺时区")
    return t


def audit(summary, rows):
    offsets = summary["startOffsetsSec"]
    if len(offsets) != 10 or not all(isinstance(k, str) and k for k in offsets):
        raise ValueError("需要十个机位")
    if not summary["model"] or not all(math.isfinite(v) and v >= 0 for v in offsets.values()):
        raise ValueError("缺模型或非法起始时间")
    start = stamp(summary["start"])
    by_camera = {cam: [] for cam in offsets}
    latency = []
    total = 0
    for r in rows:
        cam = r["cameraId"]
        if cam not in by_camera or r["ok"] is not True or r["model"] != summary["model"]:
            raise ValueError("未知机位、采样失败或模型不一致")
        n = r["sample"]
        if (
            type(n) is not int
            or n not in range(20)
            or not n * 30000 <= r["mediaMs"] < (n + 1) * 30000
            or type(r["frameSeq"]) is not int
            or r["frameSeq"] < 0
            or not r["sessionId"]
        ):
            raise ValueError("媒体采样点或源帧记录不符")
        captured = stamp(r["captureTime"])
        published = stamp(r["publishTime"])
        delta = (captured - start).total_seconds() - offsets[cam]
        if (
            not 30 * n <= delta < 30 * (n + 1)
            or published < captured
            or published >= start + timedelta(seconds=600)
        ):
            raise ValueError("采集或发布时间超出窗口")
        states = r["states"]
        if not isinstance(states, str) or not states or set(states) - set("fpcu"):
            raise ValueError("缺少逐座结果或包含非法状态")
        expected = dict(
            zip(
                ("AVAILABLE", "OCCUPIED", "RESERVED_BY_ITEM", "UNKNOWN"),
                (states.count(ch) for ch in "fpcu"),
                strict=True,
            )
        )
        if expected != r["count"]:
            raise ValueError("四态数量与逐座记录不符")
        for k in ("inferMs", "outputMs"):
            if not math.isfinite(r[k]) or r[k] < 0:
                raise ValueError("非法耗时")
        if r["inferMs"] > r["outputMs"]:
            raise ValueError("推理时间超过采集到输出时间")
        latency.append((r["inferMs"], r["outputMs"]))
        total += len(states)
        by_camera[cam].append(r)
    sessions = set()
    for frames in by_camera.values():
        frames.sort(key=lambda r: r["sample"])
        if [r["sample"] for r in frames] != list(range(20)):
            raise ValueError("缺少或重复采样")
        if len({r["sessionId"] for r in frames}) != 1 or len({len(r["states"]) for r in frames}) != 1:
            raise ValueError("同路的会话或座位数变化")
        sessions.add(frames[0]["sessionId"])
        for a, b in zip(frames[:-1], frames[1:], strict=True):
            if b["frameSeq"] <= a["frameSeq"]:
                raise ValueError("重复或乱序源帧")
    if len(sessions) != 10:
        raise ValueError("机位共用会话")
    gaps = []
    if summary["durationSec"] != 600:
        gaps.append("duration")
    if summary["physicalViews"] != 10:
        gaps.append("physicalViews")
    if any(offsets.values()):
        gaps.append("startOffsetsSec")
    if summary["mode"] != "MP4":
        gaps.append("mode")
    rank = math.ceil(0.95 * len(latency)) - 1
    return dict(
        frames=len(latency),
        positions=total,
        physicalViews=summary["physicalViews"],
        perCamera={k: len(v) for k, v in by_camera.items()},
        gaps=gaps,
        inferP95ms=sorted(x for x, _ in latency)[rank],
        outputP95ms=sorted(x for _, x in latency)[rank],
    )


def fixture():
    start = datetime.fromisoformat("2026-01-01T00:00:00Z")
    offsets = {f"cam{i}": 0 for i in range(10)}
    summary = dict(
        start=start.isoformat(),
        durationSec=600,
        physicalViews=10,
        mode="MP4",
        model="fixture",
        startOffsetsSec=offsets,
    )
    rows = []
    for cam in offsets:
        for i in range(20):
            t = start + timedelta(seconds=i * 30)
            rows.append(
                dict(
                    cameraId=cam,
                    sessionId=cam,
                    model="fixture",
                    sample=i,
                    frameSeq=i * 750,
                    mediaMs=i * 30000 + 17,
                    captureTime=t.isoformat(),
                    publishTime=(t + timedelta(milliseconds=2)).isoformat(),
                    states="fpcu",
                    count=dict(AVAILABLE=1, OCCUPIED=1, RESERVED_BY_ITEM=1, UNKNOWN=1),
                    ok=True,
                    inferMs=1,
                    outputMs=2,
                )
            )
    return summary, rows


def test_complete_and_shared_views():
    summary, rows = fixture()
    assert audit(summary, rows[::-1])["gaps"] == []
    assert audit(summary | {"physicalViews": 4}, rows)["gaps"] == ["physicalViews"]


def test_invalid_evidence():
    import pytest

    summary, rows = fixture()
    with pytest.raises(ValueError):
        audit(summary, rows[1:])
    with pytest.raises(ValueError):
        audit(summary, rows + [rows[0]])
    for change in (
        {"frameSeq": 0},
        {"mediaMs": 0},
        {"states": "f"},
        {"sessionId": "other"},
        {"ok": False},
        {"outputMs": math.nan},
        {"count": {}},
        {"cameraId": "other"},
    ):
        with pytest.raises(ValueError):
            audit(summary, [rows[0], rows[1] | change, *rows[2:]])


if __name__ == "__main__":
    parser = ArgumentParser(description="核对十路采样完整性和实拍机位数")
    parser.add_argument("folder", type=Path)
    folder = parser.parse_args().folder
    with (folder / "frames.jsonl").open(encoding="utf-8-sig") as stream:
        report = audit(
            json.loads((folder / "summary.json").read_text(encoding="utf-8-sig")),
            (json.loads(line) for line in stream if line.strip()),
        )
    print(json.dumps(report, ensure_ascii=False))
    raise SystemExit(1 if report["gaps"] else 0)
