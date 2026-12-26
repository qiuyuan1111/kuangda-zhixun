"""Deterministic evidence. An LLM cannot set a count, mark an empty seat or publish a frame."""

from collections import Counter
from math import ceil

from ..counts import count_states
from ..streaming import STEP
from .evidence import SAMPLES, Channel, Frame

CAUSES = {
    "MANUAL_UNKNOWN": ("人工判为未知", "本次复核仍看不清，已保留为未知。"),
    "UNMAPPED": ("需补画面定位", "座位图上有这个座位，但录像中没有可核对的标定区域。请在原机位补标。"),
    "REGION_ONLY": ("区域待核实", "已找回座位区域，空闲证据不足。可查看相邻画面。"),
    "NO_ANCHOR": ("标定点缺失", "检查该座位在画面中是否可见，重新核对标定。"),
    "REGISTRATION_FAILED": ("画面对齐失败", "对照原机位检查画面是否移动，重新配准后再复测。"),
    "INFERENCE_FAILED": ("推理失败", "核对模型和推理服务日志，复跑故障采样点。"),
    "UNCERTAIN": ("识别不确定", "对比相邻采样点，放大该位置复核遮挡和物品。"),
    "AWAIT_CONFIRMATION": ("等待下一帧", "第一次检测到有人，等待相邻有效采样确认。"),
    "MISSING": ("缺少观测", "检查取帧和该位置的检测记录。"),
}
FAILURES = {
    "LAYOUT_MISMATCH": "教室布局与位置映射不一致",
    "CALIBRATION_MISMATCH": "视频与标定版本不一致",
    "INPUT_OR_INFERENCE_FAILED": "录像读取或模型推理失败",
}


def counts(c: Channel, f: Frame):
    return count_states(
        {
            "roomId": c.room,
            "layoutVersion": c.version,
            "seats": [s.as_payload(k) for k, s in f.seats.items()],
        },
        c.room,
        c.version,
        c.positions,
    )


def reason(seat):
    return (seat.reason or "MISSING") if not seat.valid or seat.state == "UNKNOWN" else None


def time_checks(c):
    # A replay may run faster than wall time. Do not expire it like a LIVE frame.
    windows = [f.media_ms // STEP for f in c.frames]
    gaps = len(set(range(SAMPLES)) - set(windows))
    unordered = sum(
        a.sequence >= b.sequence or a.media_ms >= b.media_ms
        for a, b in zip(c.frames, c.frames[1:], strict=False)
    )
    values = sorted(f.inference_ms for f in c.frames)
    return {
        "gaps": gaps,
        "unordered": unordered,
        "samples": len(c.frames),
        "p95": values[ceil(0.95 * len(values)) - 1] if values else None,
        "slow": sum(v >= STEP for v in values),
    }


def seat_checks(c):
    occurrences = Counter()
    persistent = set()
    mapping = set()
    alignment = 0
    for f in c.frames:
        failed = False
        for pos, seat in f.seats.items():
            code = reason(seat)
            if code in ("UNMAPPED", "NO_ANCHOR"):
                mapping.add(pos)
            if code in ("REGISTRATION_FAILED", "INFERENCE_FAILED", "MISSING"):
                failed = True
            if code == "UNCERTAIN":
                occurrences[pos] += 1
                if occurrences[pos] >= 3:
                    persistent.add(pos)
        alignment += int(failed)
    return {"mapping": len(mapping), "recurring": len(persistent), "faultFrames": alignment}


def summary(c):
    timing, quality = time_checks(c), seat_checks(c)
    failure = FAILURES.get(c.failure, "")
    issues = []
    if failure:
        issues.append(failure)
    if timing["gaps"]:
        issues.append(f"缺 {timing['gaps']} 个采样点")
    if timing["unordered"]:
        issues.append("采样顺序异常")
    if timing["slow"]:
        issues.append(f"{timing['slow']} 次推理达到 30 秒")
    if quality["faultFrames"]:
        issues.append(f"{quality['faultFrames']} 帧存在观测故障")
    level = "error" if issues else "ok"
    if quality["mapping"]:
        issues.append(f"{quality['mapping']} 座需补定位")
    if quality["recurring"]:
        issues.append(f"{quality['recurring']} 个位置反复不确定")
    if issues and level == "ok":
        level = "check"
    return {
        "ref": c.ref,
        "room": c.room,
        "capacity": len(c.positions),
        "version": c.version,
        "level": level,
        "issues": issues,
        **timing,
        **quality,
        "last": counts(c, c.frames[-1]) if c.frames else None,
    }


def diagnosis(c, f):
    grouped = Counter(filter(None, (reason(s) for s in f.seats.values())))
    causes = []
    for code, n in grouped.most_common():
        label, action = CAUSES.get(code, ("其他异常", "请核对该位置的原始观测。"))
        causes.append({"code": code, "count": n, "label": label, "action": action})
    uncertain = Counter(
        pos for sample in c.frames for pos, s in sample.seats.items() if reason(s) == "UNCERTAIN"
    )
    seats = []
    for pos, s in f.seats.items():
        row, col = c.positions[pos]
        why = reason(s)
        seats.append(
            {
                "id": pos,
                "row": row,
                "col": col,
                "state": s.state if s.valid else "UNKNOWN",
                "reason": why,
                "uncertain": uncertain[pos],
                "canCheck": why
                not in ("UNMAPPED", "NO_ANCHOR", "REGISTRATION_FAILED", "MISSING", "INFERENCE_FAILED"),
                "region": pos in c.regions,
            }
        )
    return {
        "ref": c.ref,
        "room": c.room,
        "sample": f.number,
        "mediaMs": f.media_ms,
        "frameSeq": f.sequence,
        "counts": counts(c, f),
        "inferenceMs": f.inference_ms,
        "causes": causes,
        "seats": seats,
        "timeline": [
            {"sample": item.number, "mediaMs": item.media_ms, "unknown": counts(c, item)["UNKNOWN"]}
            for item in c.frames
        ],
    }


def patrol(channels):
    entries = [summary(c) for c in channels]
    return {
        "rooms": entries,
        "total": len(entries),
        "expected": len(entries) * SAMPLES,
        "checked": sum(c["samples"] for c in entries),
        "errors": sum(c["level"] == "error" for c in entries),
        "watch": sum(c["level"] == "check" for c in entries),
        "mappedMissing": sum(c["mapping"] for c in entries),
        "restored": sum(len(c.regions) for c in channels),
        "capacity": sum(c["capacity"] for c in entries),
    }
