"""内部观测溯源。置信度只来自检测器，缺失时保持 NULL。"""

from dataclasses import dataclass
from datetime import UTC
from decimal import Decimal, InvalidOperation


@dataclass(frozen=True)
class Detection:
    person: bool | None
    item: bool | None
    confidence: float | None
    reason: str | None = None

    @classmethod
    def failed(cls):
        return cls(None, None, None, "INFERENCE_FAILED")


def score(value):
    if value is None:
        return None
    try:
        v = Decimal(str(value))
        if v.is_finite() and 0 <= v <= 1:
            return v.quantize(Decimal("0.0001"))
    except InvalidOperation:
        pass
    raise ValueError("置信度应位于 [0,1]")


def save_observations(cur, session, sample, seats, published_at):
    """调用方管理事务。整帧使用同一发布时间，便于按帧对账。"""
    if (
        not seats
        or sample.capture_time.utcoffset() is None
        or published_at.utcoffset() is None
        or published_at < sample.capture_time
    ):
        raise ValueError("采集或发布时间无效")
    captured = sample.capture_time.astimezone(UTC).replace(tzinfo=None)
    published = published_at.astimezone(UTC).replace(tzinfo=None)
    rows = []
    for pos, seat in seats.items():
        obs = sample.observations.get(pos)
        if (not obs or obs.reason) and (seat.valid or seat.state != "UNKNOWN"):
            raise ValueError("异常观测只能写为无效未知")
        rows.append(
            (
                session,
                sample.number,
                pos,
                sample.frame_seq,
                sample.media_ms,
                captured,
                obs.person if obs else None,
                obs.item if obs else None,
                score(getattr(obs, "confidence", None)),
                seat.state,
                seat.valid,
                seat.reason,
                published if seat.state != "UNKNOWN" else None,
                published,
            )
        )
    cur.executemany(
        """INSERT INTO seat_observation
        (session_id,sample_no,pos_id,frame_seq,media_ms,capture_time,person_seen,item_seen,
         confidence,state,valid,reason,confirmed_at,publish_time)
        VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
        rows,
    )


def trace(db, room, layout, session, number, pos):
    """仅供 B 内部复核，限定房间和版本，不向业务接口返回素材、身份或检测框。"""
    with db.transaction() as cur:
        cur.execute(
            """SELECT t.task_id,t.room_id,t.layout_version,t.input_kind,t.source,t.media_ref,
                s.session_id,s.model_version,s.camera_id,o.sample_no,o.pos_id,o.frame_seq,
                o.media_ms,o.capture_time,o.publish_time,o.confidence,o.state,o.valid,o.reason
            FROM seat_observation o JOIN monitoring_session s USING (session_id)
            JOIN monitoring_task t USING (task_id)
            WHERE t.room_id=%s AND t.layout_version=%s AND o.session_id=%s
            AND o.sample_no=%s AND o.pos_id=%s""",
            (room, layout, session, number, pos),
        )
        return cur.fetchone()


def traced_runs(db):
    """#136 的 run_test 可用此持久化适配器替换普通 TestRuns。"""
    from datetime import datetime

    from .infrastructure.observations import TestRuns

    class TracedRuns(TestRuns):
        def record(self, session, sample, seats):
            with self.db.transaction() as cur:
                save_observations(cur, session, sample, seats, datetime.now(UTC))

    return TracedRuns(db)
