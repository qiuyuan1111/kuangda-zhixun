"""IF-B-02/03. 读请求不写观测。库内时刻为 UTC，外部时间必须带时区。"""

import re
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse


class ReadError(Exception):
    def __init__(self, code):
        super().__init__(code)
        self.code = code


def instant(value):
    if not isinstance(value, str) or not re.fullmatch(
        r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,6})?(?:Z|[+-][0-9]{2}:[0-9]{2})",
        value,
    ):
        raise ReadError(40001)
    try:
        return datetime.fromisoformat(value).astimezone(UTC)
    except (ValueError, OverflowError) as exc:
        raise ReadError(40001) from exc


@dataclass(frozen=True)
class Window:
    start: datetime
    end: datetime | None
    page: int
    size: int

    @classmethod
    def parse(cls, params):
        keys = set(params)
        time_keys = keys - {"page", "pageSize"}
        if time_keys not in ({"at"}, {"from", "to"}):
            raise ReadError(40001)
        start = instant(params["at"] if "at" in keys else params["from"])
        end = instant(params["to"]) if "to" in keys else None
        page, size = params.get("page", "1"), params.get("pageSize", "20")
        if (end and end <= start) or not all(re.fullmatch(r"[1-9][0-9]*", v) for v in (page, size)):
            raise ReadError(40001)
        if len(size) > 3 or int(size) > 100 or len(page) > 16:
            raise ReadError(40001)
        return cls(start, end, int(page), int(size))


@dataclass(frozen=True)
class Layout:
    version: int
    positions: tuple[str, ...]


def snapshot(frame, layout, invalidated, now, ttl=90):
    """按整帧核对布局。年龄恰为 T 时保留原观测，读取不会延长有效期。"""
    if not frame or frame["layoutVersion"] != layout.version:
        raise ReadError(40401)
    positions = [s["posId"] for s in frame["seats"]]
    if (
        not positions
        or len(set(positions)) != len(positions)
        or len(positions) != len(layout.positions)
        or set(positions) != set(layout.positions)
    ):
        raise ReadError(50301)
    age = now - instant(frame["captureTime"])
    if invalidated or age < timedelta(0) or age > timedelta(seconds=ttl):
        return {
            **frame,
            "seats": [{"posId": pos, "state": "UNKNOWN", "valid": False} for pos in positions],
        }
    return frame


def _stamp(dt):
    return dt.replace(tzinfo=UTC).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def _frames(rows):
    frames = {}
    for r in rows:
        key = (r["session_id"], r["sample_no"])
        if key not in frames:
            frames[key] = dict(
                roomId=r["room_id"],
                layoutVersion=r["layout_version"],
                cameraId=r["camera_id"],
                sessionId=str(r["session_id"]),
                captureTime=_stamp(r["capture_time"]),
                publishTime=_stamp(r["publish_time"]),
                source=r["source"],
                modelVersion=r["model_version"],
                seats=[],
            )
        frame = frames[key]
        if frame["captureTime"] != _stamp(r["capture_time"]) or frame["publishTime"] != _stamp(
            r["publish_time"]
        ):
            raise ReadError(50301)
        frame["seats"].append(dict(posId=r["pos_id"], state=r["state"], valid=bool(r["valid"])))
    return list(frames.values())


_COLUMNS = """t.room_id,t.layout_version,t.source,s.session_id,s.camera_id,s.model_version,
           o.sample_no,o.capture_time,o.publish_time,o.pos_id,o.state,o.valid"""
_JOIN = """JOIN monitoring_session s ON s.session_id=o.session_id
          JOIN monitoring_task t ON t.task_id=s.task_id"""


class FrameReader:
    def __init__(self, db):
        self.db = db

    def current(self, room, version):
        with self.db.transaction() as cur:
            cur.execute(
                f"""SELECT {_COLUMNS},c.invalidated_at FROM seat_current_state c
                JOIN seat_observation o USING(session_id,sample_no,pos_id) {_JOIN}
                WHERE c.room_id=%s AND c.layout_version=%s AND t.room_id=c.room_id
                AND t.layout_version=c.layout_version AND s.camera_id IS NOT NULL
                ORDER BY o.pos_id""",
                (room, version),
            )
            rows = cur.fetchall()
        frames = _frames(rows)
        if len(frames) > 1:
            raise ReadError(50301)
        return (frames[0] if frames else None, any(r["invalidated_at"] is not None for r in rows))

    def history(self, room, window):
        # 仅查已生成日常发布事件的会话。按帧分页后再展开位置，避免截断大教室。
        bounds = (
            "o.capture_time=%s" if window.end is None else "o.capture_time>=%s AND o.capture_time<%s"
        )
        args = [room, window.start.replace(tzinfo=None)]
        if window.end:
            args.append(window.end.replace(tzinfo=None))
        selection = f"""SELECT DISTINCT o.capture_time,o.session_id,o.sample_no
            FROM seat_observation o {_JOIN}
            WHERE t.room_id=%s AND s.camera_id IS NOT NULL AND {bounds}
            AND EXISTS(SELECT 1 FROM monitoring_event e WHERE e.session_id=o.session_id
              AND e.sample_no=o.sample_no AND e.event_type='STATE_PUBLISHED')"""
        with self.db.transaction() as cur:
            cur.execute(f"SELECT COUNT(*) AS n FROM ({selection}) f", args)
            total = cur.fetchone()["n"]
            cur.execute(
                f"""SELECT {_COLUMNS} FROM ({selection}
                ORDER BY o.capture_time,o.session_id,o.sample_no LIMIT %s OFFSET %s) f
                JOIN seat_observation o USING(session_id,sample_no,capture_time) {_JOIN}
                ORDER BY o.capture_time,o.session_id,o.sample_no,o.pos_id""",
                [*args, window.size, (window.page - 1) * window.size],
            )
            frames = _frames(cur.fetchall())
        return dict(items=frames, page=window.page, pageSize=window.size, total=total)


_ERRORS = {
    40001: "参数错误",
    40101: "未认证",
    40301: "无权访问此对象",
    40302: "教室不可用",
    40401: "资源不存在",
    42901: "请求过于频繁",
    50001: "服务内部错误",
    50301: "依赖暂不可用",
}


def read_router(reader, authorize, active, *, ttl=90, clock=lambda: datetime.now(UTC)):
    """authorize 校验令牌、教室和用途后返回服务身份。active 核实 A 资格并返回当前布局。"""
    router = APIRouter(prefix="/api/v1/monitor/rooms/{roomId}/states")
    if ttl <= 0:
        raise ValueError("有效期必须大于零")

    def query(request, room, history):
        trace = str(uuid4())
        code, data = 0, None
        try:
            raw = request.headers.get("X-Trace-Id", trace)
            if len(raw) != 36 or str(UUID(raw)) != raw.lower():
                raise ReadError(40001)
            trace = raw
            auth = request.headers.getlist("authorization")
            if len(auth) != 1 or not re.fullmatch(r"(?i:Bearer) [^\s]+", auth[0]):
                raise ReadError(40101)
            params = request.query_params
            if (
                len(params.multi_items()) != len(params)
                or not 1 <= len(room) <= 64
                or (not history and params)
            ):
                raise ReadError(40001)
            window = Window.parse(params) if history else None
            caller = authorize(auth[0][7:], room, window)
            if history:
                if caller not in ("SERVICE_D", "SERVICE_E"):
                    raise ReadError(40301)
                data = reader.history(room, window)
            else:
                if caller not in ("SERVICE_C", "SERVICE_D"):
                    raise ReadError(40301)
                layout = active(room, trace)
                frame, invalidated = reader.current(room, layout.version)
                data = snapshot(frame, layout, invalidated, clock(), ttl)
        except ReadError as exc:
            code = exc.code
        except ValueError:
            code = 40001
        except Exception as exc:
            code = getattr(exc, "code", 50001)
            if code not in _ERRORS:
                code = 50001
        return JSONResponse(
            {"code": code, "message": _ERRORS.get(code, "ok"), "traceId": trace, "data": data},
            status_code=code // 100 if code else 200,
            headers={"X-Trace-Id": trace},
        )

    @router.get("/latest")
    def latest(request: Request, roomId: str):
        return query(request, roomId, False)

    @router.get("/history")
    def history(request: Request, roomId: str):
        return query(request, roomId, True)

    return router
