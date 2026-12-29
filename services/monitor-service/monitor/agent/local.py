"""Isolated loopback host for a single operator. Never mounted by monitor.main."""

import secrets
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from datetime import UTC, datetime
from pathlib import Path
from threading import Lock
from typing import Literal

from fastapi import FastAPI, Request
from fastapi.responses import HTMLResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, ConfigDict, Field, TypeAdapter

from .checks import diagnosis, patrol
from .corrections import Journal, effective
from .models import catalog
from .planner import Planner
from .review import Reviewer
from .settings import LIMIT, Control, ListModels, SetupError, Start, Stop


class Intent(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    action: Literal["open", "frame", "patrol", "diagnose", "review", "confirm", "undo", "manual"]
    decision: Literal["AVAILABLE", "OCCUPIED", "RESERVED_BY_ITEM", "UNKNOWN"] | None = None
    ref: str = Field(default="", max_length=64)
    number: int = Field(default=0, ge=0, lt=20)
    position: str = Field(default="", max_length=100)
    ticket: str = Field(default="", max_length=64)
    revision: int = Field(default=0, ge=0)


command = TypeAdapter(Intent | Start | Stop | ListModels)


class Assistant:
    def __init__(self, survey, evidence, planner, *, limit=LIMIT):
        self.limit = limit
        self.survey = survey
        self.evidence = evidence
        self.review = Reviewer(evidence, survey.channels)
        self.planner = planner
        self.channels = {c.ref: c for c in survey.channels}
        self.busy = Lock()
        self.paid_calls = 0
        if evidence is not None:
            self.journal = Journal(
                evidence.cache.with_suffix(".sqlite3"),
                survey.fingerprint + "/" + survey.created.isoformat(),
            )

    def reserve(self):
        # All paid operations share the same single-worker queue and process budget.
        if self.paid_calls >= self.limit:
            return False
        self.paid_calls += 1
        return True

    def plan(self, intent, channels, frame=None, review=None, *, control=None):
        planner = control.select(intent.action) if control else self.planner
        if planner.provider != "rules" and not self.reserve():
            answer = Planner("rules").investigate(channels, frame, review)
            return dict(answer, fallback=True)
        return planner.investigate(channels, frame, review)

    def inspect(self, channels, changes, verify=False):
        import shutil

        report = patrol(channels)
        report["changes"] = changes
        report["checkedAt"] = datetime.now(UTC).isoformat()
        disk = shutil.disk_usage(self.evidence.worker.root)
        report["freeGiB"] = round(disk.free / (1024**3), 1)
        validate = self.evidence.worker.checked if verify else self.evidence.worker.file
        for room in report["rooms"]:
            try:
                validate("videos/" + room["ref"] + ".mp4")
            except (OSError, ValueError):
                report["watch"] -= int(room["level"] == "check")
                report["errors"] += int(room["level"] != "error")
                room["level"] = "error"
                room["issues"].insert(0, "录像不可读或与采样记录不符")
        return report

    def run(self, intent, control=None):
        if isinstance(intent, ListModels):
            return {"models": control.list_models(intent)}
        if isinstance(intent, (Start, Stop)):
            if isinstance(intent, Start):
                control.start(intent, self.reserve)
                if self.limit == 1 and control.active.planner.provider != "rules":
                    print("Probe verified", intent.provider, self.paid_calls, flush=True)
            else:
                control.active = None
            return {"control": control.status(self.paid_calls, self.limit)}
        latest = self.journal.latest()
        channels, changes = effective(self.survey.channels, latest)
        if intent.action == "open":
            return {
                "survey": self.inspect(channels, changes),
                "model": self.survey.model,
                "indexed": self.survey.created.isoformat(),
                "modelCatalog": catalog("deepseek"),
                "openaiCatalog": catalog(),
                "control": (control or Control()).status(self.paid_calls, self.limit),
            }
        if intent.action == "patrol":
            data = self.inspect(channels, changes, verify=True)
            plan = self.plan(intent, channels, control=control)
            focus = plan["focus"]
            if data["errors"]:
                plan.update(focus=None, execution="存在录像或采样故障，已暂停自动复核。")
            elif focus and plan["tool"] in ("uncertain", "transition"):
                try:
                    proof = self.review.run(focus["ref"], focus["position"], focus["number"])
                    labels = {"PERSON": "有人就座", "ITEM": "物品占座"}
                    conclusion = labels.get(proof["opinion"])
                    plan.update(
                        execution=f"重新检测 {len(proof['points'])} 帧。"
                        + (
                            "建议核实" + conclusion + "，等待你确认。"
                            if conclusion
                            else "证据不足或冲突，保留原判。"
                        ),
                        hits=[p["hit"] for p in proof["points"]],
                    )
                except (ValueError, OSError, RuntimeError):
                    plan["execution"] = "局部画面核验失败，未产生纠错建议。"
            elif plan["tool"] == "layout":
                plan["execution"] = "已核对逐座标定表，无法定位的位置需在原机位补标。"
            else:
                plan["execution"] = "已核对采样时序，未改动座位状态。"
            return {"survey": data, "plan": plan}
        room = next((c for c in channels if c.ref == intent.ref), None)
        if room is None:
            raise ValueError("教室不在本次巡检范围内")
        sample = next((f for f in room.frames if f.number == intent.number), None)
        if not sample:
            raise ValueError("这个采样点没有可读取的观测")
        if intent.action == "frame":
            return diagnosis(room, sample)
        if intent.action == "diagnose":
            return {"plan": self.plan(intent, [room], sample, control=control)}
        if intent.position not in sample.seats:
            raise ValueError("该座位不属于当前教室")
        target = (room.ref, sample.number, intent.position)
        raw = next(f for f in self.channels[room.ref].frames if f.number == sample.number).seats[
            intent.position
        ]
        revision, corrected = latest.get(target, (0, None))
        if intent.action in ("confirm", "undo", "manual"):
            if (intent.action == "manual") != (intent.decision is not None):
                raise ValueError("请选择人工判定结果")
            self.journal.change(
                target,
                raw.state,
                intent.revision,
                intent.ticket,
                intent.action == "undo",
                decision=intent.decision,
            )
            new, records = effective(self.survey.channels, self.journal.latest())
            return {"survey": self.inspect(new, records)}
        result = self.review.run(room.ref, intent.position, intent.number)
        if not corrected:
            result["proposal"] = self.journal.propose(target, raw, result["points"], revision)
            permission = self.journal.propose(target, raw, result["points"], revision, manual=True)
            if permission:
                result["manual"] = {"ticket": permission["ticket"], "revision": revision}
        else:
            result["confirmed"] = corrected
        return {"review": result, "plan": self.plan(intent, [room], sample, result, control=control)}


def local_app(assistant, dist: Path, port: int):
    from asyncio import get_running_loop, shield

    host = f"127.0.0.1:{port}"
    origin = f"http://{host}"
    sessions: dict[str, Control] = {}
    entry = secrets.token_urlsafe(32)
    # Auth is deliberately limited to a single-user loopback test session.
    # The shared service continues using its own production JWT checks.
    cookie = f"b_agent_{port}"
    pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="b-agent")
    html = (dist / "index.html").read_text(encoding="utf-8")
    tag = """<meta name="b-monitor-workbench" content="local">
<style>
.mast .tabs a:not([href="/admin/monitor/agent"]),.mast .account .el-dropdown {display:none}
.mast .account::after {content:"本机 · 监测管理员";color:#42675f;font-size:14px}
</style>
<script>localStorage.setItem('campus.demo.role','MONITOR_ADMIN')</script>"""
    html = html.replace("</head>", tag + "</head>")

    @asynccontextmanager
    async def lifespan(_):
        yield
        sessions.clear()
        pool.shutdown(wait=False, cancel_futures=True)

    app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

    @app.middleware("http")
    async def loopback(request: Request, call_next):
        if (
            not request.client
            or request.client.host != "127.0.0.1"
            or request.headers.get("host") != host
            or (
                request.headers.get("sec-fetch-site") not in (None, "same-origin", "none")
                and not (request.method == "GET" and request.headers.get("sec-fetch-mode") == "navigate")
            )
        ):
            return JSONResponse({"message": "只允许本机访问"}, status_code=403)
        response = await call_next(request)
        response.headers["Cache-Control"] = "no-store"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Content-Security-Policy"] = (
            "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; "
            "script-src 'self' 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; object-src 'none'"
        )
        return response

    @app.get("/")
    @app.get("/admin/monitor")
    @app.get("/admin/monitor/agent")
    def index():
        result = HTMLResponse(html)
        result.set_cookie(
            cookie + "_entry", entry, httponly=True, samesite="strict", path="/local/b-agent"
        )
        return result

    @app.post("/local/b-agent")
    async def analyze(request: Request):
        token = request.cookies.get(cookie, "")
        control = sessions.get(token)
        if (
            request.headers.get("origin") != origin
            or request.headers.get("x-demo-role") != "MONITOR_ADMIN"
            or not secrets.compare_digest(
                request.cookies.get(cookie + "_entry", "").encode(), entry.encode()
            )
        ):
            return JSONResponse({"message": "请在本机重新打开监测助手"}, status_code=403)
        if request.headers.get("content-type") != "application/json":
            return JSONResponse({"message": "仅接受 JSON"}, status_code=415)
        raw = bytearray()
        async for block in request.stream():
            if len(raw) + len(block) > 4096:
                return JSONResponse({"message": "请求过长"}, status_code=413)
            raw.extend(block)
        try:
            intent = command.validate_json(raw)
        except ValueError:
            return JSONResponse({"message": "请检查配置、教室或采样点参数。"}, status_code=400)
        finally:
            raw.clear()

        if control is None:
            if intent.action != "open":
                return JSONResponse({"message": "会话已结束，请刷新助手页面。"}, status_code=403)
            if len(sessions) >= 32:
                sessions.pop(next(iter(sessions)))
            token = secrets.token_urlsafe(32)
            control = sessions[token] = Control()

        def perform():
            result = assistant.run(intent, control)
            if "plan" in result:
                result["control"] = control.status(assistant.paid_calls, assistant.limit)
            return result

        if intent.action in ("open", "frame"):
            try:
                reply = JSONResponse(perform())
                if intent.action == "open":
                    reply.set_cookie(
                        cookie, token, httponly=True, samesite="strict", path="/local/b-agent"
                    )
                return reply
            except ValueError:
                return JSONResponse({"message": "找不到该教室或采样点"}, status_code=404)
        if not assistant.busy.acquire(blocking=False):
            return JSONResponse({"message": "助手正在分析，请稍后重试"}, status_code=429)
        future = get_running_loop().run_in_executor(pool, perform)
        future.add_done_callback(lambda _: assistant.busy.release())
        try:
            return await shield(future)
        except SetupError as error:
            return JSONResponse({"message": str(error)}, status_code=422)
        except ValueError as error:
            detail = str(error)
            if not detail.startswith(
                (
                    "座位没有",
                    "该座位",
                    "画面与",
                    "本次回放",
                    "这个采样点",
                    "教室不在",
                    "复核建议",
                    "记录已变化",
                )
            ):
                detail = "无法核对该画面，请检查录像、机位与采样时点"
            return JSONResponse({"message": detail}, status_code=422)
        except Exception:
            return JSONResponse({"message": "无法读取复核证据，请检查本机录像与模型"}, status_code=503)

    app.mount("/assets", StaticFiles(directory=dist / "assets"))
    return app
