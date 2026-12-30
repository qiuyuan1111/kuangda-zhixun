"""E 巡检。每次请求以一条 SELECT 读取授权机位和各自最新的实时会话。"""

import re
from datetime import UTC, timedelta

from fastapi import APIRouter, Request

from .domain import Fault
from .http_response import request_trace, respond
from .interruptions import expired
from .publishing import stamp

# 实时帧的采样序号与采集时间单调递增，倒序读取主键避免每轮聚合全部历史座位。
# 先按机位限定会话。恢复信号沿用故障发生时间，以 event_id 决定同一时刻的先后。
_QUERY = """
SELECT c.room_id, c.camera_id, s.started_at, s.ended_at, t.status,
       (SELECT o.capture_time FROM seat_observation o
        WHERE o.session_id=s.session_id ORDER BY o.sample_no DESC LIMIT 1) AS observed,
       (SELECT o.capture_time FROM seat_observation o
        WHERE o.session_id=s.session_id AND o.valid=1 ORDER BY o.sample_no DESC LIMIT 1) AS last_valid,
       e.event_type, e.occurred_at, e.recovered_at
FROM camera c
LEFT JOIN monitoring_session s ON s.session_id=(
    SELECT h.session_id FROM monitoring_session h
    JOIN monitoring_task m ON m.task_id=h.task_id
    WHERE h.camera_id=c.camera_id AND m.room_id=c.room_id AND m.source IN ('LIVE','SIMULATED')
    ORDER BY h.started_at DESC,h.session_id DESC LIMIT 1)
LEFT JOIN monitoring_task t ON t.task_id=s.task_id
LEFT JOIN monitoring_event e ON e.event_id=(
    SELECT f.event_id FROM monitoring_event f
    WHERE f.session_id=s.session_id AND f.event_type IN ('STREAM_LOST','INFERENCE_FAILED','STALE','PAUSED')
    ORDER BY f.occurred_at DESC,f.event_id DESC LIMIT 1)
WHERE c.enabled=1 AND c.room_id IN %s
ORDER BY c.room_id,c.camera_id
"""


def _utc(value):
    return value.replace(tzinfo=UTC) if value is not None else None


def health_item(row, now):
    start = _utc(row["started_at"])
    end = _utc(row["ended_at"])
    observed = _utc(row["observed"])
    valid = _utc(row["last_valid"])
    reason = row["event_type"]
    occurred = _utc(row["occurred_at"])
    recovered = _utc(row["recovered_at"])
    baseline = max(filter(None, (start, observed, recovered)), default=None)
    if not start or end or row["status"] != "RUNNING":
        status = "IDLE"
        reason = occurred = recovered = None
    elif reason and not recovered:
        status = reason
    elif expired(baseline, now):
        status = reason = "STALE"
        occurred = baseline + timedelta(seconds=90)
        recovered = None
    elif recovered and (not observed or observed < recovered):
        status = "RECOVERED"
    else:
        status = "OK" if observed else "STARTING"
    updated = max(filter(None, (baseline, end, occurred)), default=None)
    return {
        "roomId": row["room_id"],
        "cameraId": row["camera_id"],
        "status": status,
        "reason": reason,
        "lastObservationAt": stamp(observed) if observed else None,
        "lastValidAt": stamp(valid) if valid else None,
        "occurredAt": stamp(occurred) if occurred else None,
        "recoveredAt": stamp(recovered) if recovered else None,
        "updatedAt": stamp(updated) if updated else None,
    }


def health_router(db, access, clock):
    router = APIRouter()

    @router.get("/api/v1/monitor/health/rooms")
    def rooms(request: Request):
        try:
            request_trace(request)
            auth = request.headers.getlist("authorization")
            if len(auth) != 1 or not re.fullmatch(r"(?i:Bearer) [^\s]+", auth[0]):
                raise Fault(40101)
            params = request.query_params
            room = params.get("roomId")
            if params and (len(params.multi_items()) != 1 or not re.fullmatch(r"\S{1,64}", room or "")):
                raise Fault(40001)
            allowed = access.health_rooms(auth[0][7:], room)
            with db.transaction() as cur:
                cur.execute(_QUERY, (allowed,))
                rows = cur.fetchall()
        except ValueError:
            return respond(request, 40001)
        except Fault as exc:
            return respond(request, exc.code)
        now = clock()
        return respond(request, 0, [health_item(row, now) for row in rows])

    return router
