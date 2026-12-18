"""IF-B-05 HTTP 入口。"""

import json
import logging
from collections import deque
from collections.abc import Callable
from datetime import UTC, date, datetime
from threading import Lock
from time import monotonic
from typing import Annotated, Literal
from uuid import UUID, uuid4

from fastapi import Depends, FastAPI, Header, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field, model_validator

from .application import Principal, Submit
from .domain import Fault, Task

PATH = "/api/v1/monitor/tasks"
MESSAGES = {
    0: "ok",
    40001: "参数错误",
    40101: "未认证",
    40301: "无权访问此对象",
    40302: "教室不可用",
    40401: "资源不存在",
    40901: "布局版本或幂等键冲突",
    42901: "请求过于频繁",
    50001: "服务内部错误",
    50301: "依赖暂不可用",
}
log = logging.getLogger("monitor")
Identifier = Annotated[str, Field(min_length=1, max_length=64)]


class TaskInput(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    roomId: Identifier
    date: str = Field(pattern=r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    slot: str = Field(pattern=r"^S([1-9]|1[0-2])$")
    layoutVersion: int = Field(ge=1)
    inputKind: Literal["PHOTO", "VIDEO", "SEQUENCE"]
    source: Literal["REPLAY", "SIMULATED"]
    mediaRef: str = Field(pattern=r"^[A-Za-z0-9][A-Za-z0-9_-]{0,254}$")
    cameraId: Identifier | None = None

    @model_validator(mode="after")
    def check_fields(self):
        date.fromisoformat(self.date)
        if self.inputKind == "PHOTO":
            if "cameraId" in self.model_fields_set:
                raise ValueError("照片不接受 cameraId")
        elif (
            not self.cameraId
            or self.source != {"VIDEO": "REPLAY", "SEQUENCE": "SIMULATED"}[self.inputKind]
        ):
            raise ValueError("素材类型与来源或机位不一致")
        return self

    def task(self) -> Task:
        return Task(
            self.roomId,
            date.fromisoformat(self.date),
            self.slot,
            self.layoutVersion,
            self.inputKind,
            self.source,
            self.mediaRef,
            self.cameraId,
        )


class RateLimit:
    """单实例滑动窗口，每个已授权账号最多 20 次/秒。"""

    def __init__(self):
        self.lock = Lock()
        self.window = {}

    def check(self, subject: str):
        with self.lock:
            now = monotonic()
            entries = self.window.setdefault(subject, deque())
            while entries and entries[0] <= now - 1:
                entries.popleft()
            if len(entries) >= 20:
                raise Fault(42901)
            entries.append(now)


def create_app(
    submit: Submit, authenticate: Callable[[str], Principal], environment: str, *, lifespan=None
):
    app = FastAPI(
        openapi_url=None, docs_url=None, redoc_url=None, lifespan=lifespan, redirect_slashes=False
    )
    limit = RateLimit()

    def respond(request: Request, code: int, data=None) -> JSONResponse:
        status = code // 100 if code else 200
        trace = request.state.trace
        headers = {"X-Trace-Id": trace}
        if code == 42901:
            headers["Retry-After"] = "1"
        level = logging.ERROR if status >= 500 else logging.WARNING if code else logging.INFO
        log.log(
            level,
            json.dumps(
                {
                    "timestamp": datetime.now(UTC).isoformat(),
                    "level": "WARN" if level == logging.WARNING else logging.getLevelName(level),
                    "service": "monitor-service",
                    "environment": environment,
                    "traceId": trace,
                    "event": "monitor.task.submit",
                    "route": PATH,
                    "status": status,
                    "code": code,
                    "durationMs": round(1000 * (monotonic() - request.state.started), 2),
                    "outcome": "DENIED"
                    if status in (401, 403, 429)
                    else "FAILURE"
                    if code
                    else "SUCCESS",
                }
            ),
        )
        return JSONResponse(
            {"code": code, "message": MESSAGES[code], "traceId": trace, "data": data},
            status_code=status,
            headers=headers,
        )

    @app.middleware("http")
    async def trace_request(request: Request, call_next):
        request.state.started = monotonic()
        request.state.trace = str(uuid4())
        if "x-trace-id" in request.headers:
            raw = request.headers["x-trace-id"]
            try:
                if len(raw) != 36 or str(UUID(raw)) != raw.lower():
                    raise ValueError
            except ValueError:
                return respond(request, 40001)
            request.state.trace = raw
        try:
            return await call_next(request)
        except Exception:
            return respond(request, 50001)

    @app.exception_handler(RequestValidationError)
    async def invalid(request: Request, exc):
        return respond(request, 40001)

    @app.exception_handler(Fault)
    async def rejected(request: Request, exc: Fault):
        return respond(request, exc.code)

    def principal(request: Request):
        auth = request.headers.getlist("authorization")
        if len(auth) != 1:
            raise Fault(40101)
        scheme, _, token = auth[0].partition(" ")
        if scheme.lower() != "bearer" or not token.strip():
            raise Fault(40101)
        actor = authenticate(token)
        limit.check(actor.subject)
        return actor

    @app.post(PATH)
    def create_task(
        request: Request,
        body: TaskInput,
        actor: Annotated[Principal, Depends(principal)],
        key: Annotated[str, Header(alias="Idempotency-Key", min_length=1, max_length=128)],
    ):
        if not key.strip() or len(request.headers.getlist("idempotency-key")) != 1:
            raise Fault(40001)
        receipt = submit(actor, body.task(), key, request.state.trace)
        return respond(request, 0, receipt)

    return app
