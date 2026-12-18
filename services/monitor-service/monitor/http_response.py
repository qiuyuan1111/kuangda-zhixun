"""监测服务的响应与审计日志。仅记录路由模板，避免写入教室、令牌和查询参数。"""

import json
import logging
from datetime import UTC, datetime
from time import monotonic
from uuid import UUID, uuid4

from fastapi import Request
from fastapi.responses import JSONResponse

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


def request_trace(request: Request) -> str:
    if not hasattr(request.state, "trace"):
        request.state.started = monotonic()
        request.state.trace = str(uuid4())
        values = request.headers.getlist("X-Trace-Id")
        if values:
            raw = values[0]
            if len(values) != 1 or len(raw) != 36 or str(UUID(raw)) != raw.lower():
                raise ValueError("Invalid trace id")
            request.state.trace = raw
    return request.state.trace


def respond(request: Request, code: int, data=None) -> JSONResponse:
    route = getattr(request.scope.get("route"), "path", None)
    event = "monitor.task.submit" if request.method == "POST" else "monitor.request"
    if route and request.method == "GET":
        event = "monitor.state." + route.rsplit("/", 1)[-1]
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
                "environment": getattr(request.app.state, "environment", "local"),
                "traceId": trace,
                "event": event,
                "route": route or "/",
                "status": status,
                "code": code,
                "durationMs": round(1000 * (monotonic() - request.state.started), 2),
                "outcome": "DENIED" if status in (401, 403, 429) else "FAILURE" if code else "SUCCESS",
            }
        ),
    )
    return JSONResponse(
        {"code": code, "message": MESSAGES[code], "traceId": trace, "data": data},
        status_code=status,
        headers=headers,
    )
