"""Bounded investigation. Models can only request named checks on the current scope."""

import json
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass

import httpx

from .checks import seat_checks, time_checks

OPENAI_MODEL = "gpt-4.1-mini"

GUIDE = """你在分析一份教室录像回放。你只选择下一项检查，必须调用一个所提供的工具。
缺帧、故障优先排查时序。无故障时优先解决可通过画面复查的疑点，关注已有人或物品却转为不确定的情况。
缺少定位只能由人工补标。局部复核优先比较相邻证据。不要输出推理过程。"""
TASKS = {
    "timing": "检查缺帧、乱序和推理时延",
    "layout": "核对反复缺少标定或映射的座位",
    "uncertain": "查找重复出现识别不确定的座位",
    "transition": "复查有人或有物后转为不确定的座位",
    "confirmation": "检查等待下一帧的座位是否完成确认",
    "adjacent": "比较目标位置的相邻采样状态与局部检测证据",
    "compare": "对照原始观测和局部复检的差异",
}
ADVICE = {
    "timing": "优先检查取帧和推理进程，定位缺失的录像时段。",
    "layout": "先核对缺失位置的标定和布局版本，补齐前保持未知。",
    "uncertain": "优先查看多次无法判断的位置，用局部复核排查遮挡。",
    "transition": "核实目标帧与前后画面，排除遮挡和人员离座。",
    "confirmation": "核对下一次采样是否确认有人，避免把初次检测当作异常。",
    "adjacent": "对照相邻画面核实目标位置，保留原始观测。",
    "compare": "局部检测只作为复核证据，请在画面中核实位置和遮挡。",
}


@dataclass(frozen=True)
class Tool:
    name: str
    run: Callable[[], str]


def locate(tool, channels, frame):
    """Resolve the selected check to real evidence locally, never through model-supplied IDs."""
    reasons = {
        "layout": {"UNMAPPED", "NO_ANCHOR"},
        "uncertain": {"UNCERTAIN"},
        "transition": {"UNCERTAIN"},
        "confirmation": {"AWAIT_CONFIRMATION"},
    }.get(tool)
    if not reasons:
        return None
    best = None
    rank = ()
    for c in channels:
        hits = Counter(pos for f in c.frames for pos, s in f.seats.items() if s.reason in reasons)
        prior = Counter()
        for sample in c.frames:
            for pos, s in sample.seats.items():
                if s.state in ("OCCUPIED", "RESERVED_BY_ITEM") and s.valid:
                    prior[pos] += 1
        for f in [frame] if frame else c.frames:
            for pos, seat in f.seats.items():
                if seat.reason not in reasons:
                    continue
                if tool == "transition" and (
                    hits[pos] < 3
                    or not prior[pos]
                    or not any(
                        other.number < f.number
                        and other.seats[pos].valid
                        and other.seats[pos].state in ("OCCUPIED", "RESERVED_BY_ITEM")
                        for other in c.frames
                    )
                ):
                    continue
                margin = min(f.number, len(c.frames) - f.number - 1)
                score = (
                    (hits[pos] * prior[pos], margin, f.number)
                    if tool == "transition"
                    else (hits[pos], margin, f.number)
                )
                if score > rank:
                    row, col = c.positions[pos]
                    best = dict(
                        ref=c.ref,
                        room=c.room,
                        number=f.number,
                        mediaMs=f.media_ms,
                        position=pos,
                        row=row,
                        col=col,
                    )
                    rank = score
    return best


class Planner:
    def __init__(self, provider="ollama", model=None, transport=None, *, key=None):
        if provider not in ("ollama", "openai", "rules"):
            raise ValueError("未知 B_AGENT_PROVIDER")
        self.provider = provider
        self.model = model or {"openai": OPENAI_MODEL, "ollama": "qwen2.5:3b", "rules": ""}[provider]
        self.transport = transport
        self._key = key

    def choose(self, facts, options):
        # Explicit allow-list of aggregate integers. Never serialize user content,
        # position IDs, room codes, images, model traces or bearer tokens.
        safe = {
            k: facts[k]
            for k in (
                "缺帧",
                "故障帧",
                "映射缺失",
                "反复不确定",
                "待确认",
                "已复核位置",
                "曾有人或有物后不确定",
                "局部复检帧数",
                "检出人员帧数",
                "检出物品帧数",
                "未命中帧数",
            )
            if k in facts and type(facts[k]) is int
        }
        summary = json.dumps(safe, ensure_ascii=False)
        tools = [
            {
                "name": t,
                "description": TASKS[t],
                "parameters": {
                    "type": "object",
                    "properties": {},
                    "additionalProperties": False,
                    "required": [],
                },
            }
            for t in options
        ]
        with httpx.Client(
            timeout=httpx.Timeout(35, connect=2), trust_env=False, transport=self.transport
        ) as client:
            if self.provider == "ollama":
                # Small models sometimes invent arguments when given a native tool.
                # Constrain decoding to one of the enabled checks for this action.
                menu = json.dumps({n: TASKS[n] for n in options}, ensure_ascii=False)
                response = client.post(
                    "http://127.0.0.1:11434/api/chat",
                    json={
                        "model": self.model,
                        "stream": False,
                        "think": False,
                        "options": {"temperature": 0, "num_ctx": 3072, "num_predict": 96},
                        "messages": [
                            {"role": "system", "content": GUIDE + "只返回 JSON，tool 填工具名。" + menu},
                            {"role": "user", "content": summary},
                        ],
                        "format": {
                            "type": "object",
                            "properties": {"tool": {"type": "string", "enum": options}},
                            "required": ["tool"],
                            "additionalProperties": False,
                        },
                    },
                )
                args = json.loads(response.raise_for_status().json()["message"]["content"])
                if not isinstance(args, dict):
                    raise ValueError("模型未选出工具")
                name = args.pop("tool")
            elif self.provider == "openai" and self._key:
                response = client.post(
                    "https://api.openai.com/v1/responses",
                    headers={"Authorization": "Bearer " + self._key.get_secret_value()},
                    json={
                        "model": self.model,
                        "instructions": GUIDE,
                        "input": summary,
                        "store": False,
                        "max_output_tokens": 768,
                        "tool_choice": "required",
                        "parallel_tool_calls": False,
                        "tools": [{"type": "function", "strict": True, **t} for t in tools],
                    },
                )
                result = response.raise_for_status().json()["output"]
                [call] = [item for item in result if item["type"] == "function_call"]
                name, args = call["name"], json.loads(call["arguments"])
            else:
                raise ValueError("模型未启用或缺少服务端凭据")
        if not isinstance(name, str) or name not in options or args != {}:
            raise ValueError("模型请求未授权的工具或参数")
        return name

    def investigate(self, channels, frame=None, review=None):
        checks = [(time_checks(c), seat_checks(c)) for c in channels]
        facts = {
            "缺帧": sum(t["gaps"] + t["unordered"] for t, _ in checks),
            "故障帧": sum(t["slow"] + q["faultFrames"] for t, q in checks),
            "映射缺失": sum(q["mapping"] for _, q in checks),
            "反复不确定": sum(q["recurring"] for _, q in checks),
            "待确认": sum(s.reason == "AWAIT_CONFIRMATION" for s in frame.seats.values())
            if frame
            else 0,
            "已复核位置": int(review is not None),
        }

        if review:
            labels = Counter(p["hit"] for p in review["points"])
            facts.update(
                {
                    "局部复检帧数": len(review["points"]),
                    "检出人员帧数": labels["PERSON"],
                    "检出物品帧数": labels["ITEM"],
                    "未命中帧数": labels["NO_HIT"],
                }
            )

        def layout():
            affected = sum(q["mapping"] > 0 for _, q in checks)
            return f"{affected} 间教室共 {facts['映射缺失']} 个位置缺少映射或标定，已按座位去重。"

        def transition():
            return "已定位先前有人或有物、随后识别不确定的采样点。优先核对历史有效观测和不确定记录都较多的位置。"

        def uncertain():
            freq = Counter(
                (c.ref, pos)
                for c in channels
                for f in c.frames
                for pos, s in f.seats.items()
                if s.reason == "UNCERTAIN"
            )
            return (
                f"{facts['反复不确定']} 个位置至少有 3 次识别不确定。"
                f"同一位置最多出现 {max(freq.values(), default=0)} 次。"
            )

        def timing():
            slow = sum(t["slow"] for t, _ in checks)
            failed = sum(q["faultFrames"] for _, q in checks)
            return f"缺失或乱序 {facts['缺帧']} 次，推理达到 30 秒 {slow} 次，观测故障 {failed} 帧。"

        def confirmation():
            nxt = next((f for f in channels[0].frames if f.number == frame.number + 1), None)
            if not nxt:
                return "未读到下一个采样点，暂时无法确认。"
            confirmed = sum(
                s.reason == "AWAIT_CONFIRMATION" and nxt.seats[k].state == "OCCUPIED"
                for k, s in frame.seats.items()
            )
            return f"本帧 {facts['待确认']} 个位置等待确认，其中 {confirmed} 个在下一帧确认为有人。"

        def adjacent():
            hits = Counter(p["hit"] for p in review["points"])
            return (
                f"局部复检 {len(review['points'])} 帧，检测到人员 {hits['PERSON']} 帧，"
                f"检测到物品 {hits['ITEM']} 帧。未命中不能证明空闲。"
            )

        def compare():
            target = next(p for p in review["points"] if p["target"])
            before = {
                "OCCUPIED": "有人",
                "AVAILABLE": "空闲",
                "UNKNOWN": "未知",
                "RESERVED_BY_ITEM": "物品占座",
            }[target["before"]]
            hit = {
                "PERSON": "检测到人",
                "ITEM": "检测到物品",
                "AMBIGUOUS": "归属不明确",
                "NO_HIT": "未检测到明确目标",
            }[target["hit"]]
            return f"目标帧原判为{before}，放大后{hit}。未命中不能证明空闲。"

        candidates = []
        if facts["缺帧"] or facts["故障帧"]:
            candidates.append(Tool("timing", timing))
        if not frame and not review and facts["反复不确定"]:
            change = locate("transition", channels, None)
            if change:
                facts["曾有人或有物后不确定"] = 1
                candidates.append(Tool("transition", transition))
        # A missing point has no pixels to inspect. Keep it on the manual list
        # when both visual tools are actionable in the all-room patrol.
        if (
            facts["映射缺失"]
            and not facts.get("曾有人或有物后不确定")
            and (not frame or any(s.reason in ("UNMAPPED", "NO_ANCHOR") for s in frame.seats.values()))
        ):
            candidates.append(Tool("layout", layout))
        if (not frame and facts["反复不确定"]) or (
            frame and any(s.reason == "UNCERTAIN" for s in frame.seats.values())
        ):
            candidates.append(Tool("uncertain", uncertain))
        if facts["待确认"]:
            candidates.append(Tool("confirmation", confirmation))
        if review:
            candidates = [Tool("adjacent", adjacent), Tool("compare", compare)]
        if not candidates:
            candidates.append(Tool("timing", timing))

        tools = {t.name: t for t in candidates}
        name = candidates[0].name
        source = "rules"
        if self.provider != "rules":
            try:
                name = self.choose(facts, list(tools))
                source = self.provider
            except (httpx.HTTPError, ValueError, LookupError, TypeError, StopIteration, UnicodeError):
                pass
        evidence = tools[name].run()
        suggestion = ADVICE[name]
        if name == "timing" and not facts["缺帧"] and not facts["故障帧"]:
            suggestion = "采样间隔和耗时未见异常。"
            if facts["映射缺失"]:
                suggestion += ADVICE["layout"]
            elif facts["反复不确定"]:
                suggestion += ADVICE["uncertain"]
        return {
            "source": source,
            "model": self.model if source != "rules" else "",
            "fallback": source != self.provider,
            "tool": name,
            "options": [TASKS[k] for k in tools],
            "label": TASKS[name],
            "finding": evidence,
            "advice": suggestion,
            "focus": locate(name, channels, frame),
        }
