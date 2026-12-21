"""IF-B-04。每个监测会话由一个 worker 管理，恢复时重置确认历史。"""

from datetime import UTC, timedelta
from threading import RLock

from .timestamps import db_time

REASONS = {"PAUSED", "STREAM_LOST", "INFERENCE_FAILED", "STALE"}


def utc(t):
    if t.utcoffset() is None:
        raise ValueError("缺少时区")
    return t.astimezone(UTC)


def expired(last, now):
    return utc(now) - utc(last) > timedelta(seconds=90)


def _event(db, session, reason, occurred, recovered):
    """在当前机位锁内登记。恢复通知本身不清除当前态的失效标志。"""
    from .publishing import enqueue, require_realtime_source, stamp

    with db.transaction() as cur:
        cur.execute(
            """SELECT t.room_id,t.source,s.camera_id FROM monitoring_session s
            JOIN monitoring_task t USING(task_id)
            JOIN camera c ON c.camera_id=s.camera_id AND c.room_id=t.room_id
            WHERE s.session_id=%s AND s.ended_at IS NULL AND t.status='RUNNING' FOR UPDATE""",
            (session,),
        )
        row = cur.fetchone()
        if not row:
            raise ValueError("非运行会话")
        require_realtime_source(row["source"])
        cur.execute(
            """SELECT MAX(capture_time) AS last_time FROM seat_observation
                       WHERE session_id=%s AND valid=1""",
            (session,),
        )
        last = cur.fetchone()["last_time"]
        if last is not None:
            last = last.replace(tzinfo=UTC)
            if last > occurred:
                return None
        data = dict(
            roomId=row["room_id"],
            cameraId=row["camera_id"],
            type=reason,
            lastValidCaptureTime=stamp(last) if last else None,
            occurredAt=stamp(occurred),
        )
        if recovered is None:
            cur.execute(
                """UPDATE seat_current_state SET invalidated_at=%s
                        WHERE session_id=%s AND invalidated_at IS NULL""",
                (db_time(occurred), session),
            )
        else:
            data["recoveredAt"] = stamp(recovered)
        return enqueue(cur, session, reason, occurred, data, last=last, recovered=recovered)


class SessionGuard:
    """会话启动时创建。定时器调用 tick，设备与推理回调调用 interrupt、recover。"""

    def __init__(self, db, session, positions, started):
        from .domain import SeatSequence

        self.db = db
        self.session = session
        self.sequence = SeatSequence(tuple(positions), False)
        self.since = utc(started)
        self.last = None
        self.fault = None
        self.lock = RLock()

    def interrupt(self, reason, when):
        when = utc(when)
        if reason not in REASONS:
            raise ValueError("无此中断类型")
        with self.lock:
            if self.fault or when < self.since or (self.last and when < self.last.capture_time):
                return None
            if reason == "STALE" and not expired(
                max(self.since, self.last.capture_time) if self.last else self.since, when
            ):
                return None
            msg = _event(self.db, self.session, reason, when, None)
            if msg:
                self.fault = (reason, when)
                self.sequence.previous = None
            return msg

    def tick(self, when):
        return self.interrupt("STALE", when)

    def recover(self, when):
        when = utc(when)
        with self.lock:
            if not self.fault:
                return None
            reason, at = self.fault
            if when < at:
                raise ValueError("恢复时间早于中断")
            msg = _event(self.db, self.session, reason, at, when)
            if msg:
                self.fault = None
                self.since = when
            return msg

    def publish(self, sample, now):
        """失败不推进序号。中断后的确认从新帧开始，保留旧序号以防重放。"""
        from .publishing import record_frame

        now = utc(now)
        at = utc(sample.capture_time)
        with self.lock:
            if self.fault or not self.since <= at <= now or expired(at, now):
                return None
            if self.last and (
                sample.number <= self.last.number
                or sample.frame_seq <= self.last.frame_seq
                or at <= self.last.capture_time
                or (
                    sample.media_ms is not None
                    and self.last.media_ms is not None
                    and sample.media_ms <= self.last.media_ms
                )
            ):
                return None
            previous = self.sequence.previous
            if previous and expired(previous.capture_time, at):
                self.sequence.previous = None
            try:
                seats = self.sequence.accept(sample)
                if seats is None:
                    self.sequence.previous = previous
                    return None
                msg = record_frame(
                    self.db, self.session, sample, seats, self.sequence.positions, clock=lambda: now
                )
            except Exception:
                self.sequence.previous = previous
                raise
            if msg is None:
                self.sequence.previous = previous
            else:
                self.last = sample
            return msg
