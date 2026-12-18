"""只记录测试会话和观测，测试素材不覆盖日常监测快照。"""

from datetime import UTC

from ..domain import Fault, Sample, Seat, Task
from .mysql import MySQL


class TestRuns:
    def __init__(self, db: MySQL):
        self.db = db

    def pending(self, task_id: int) -> dict:
        with self.db.transaction() as cur:
            cur.execute(
                """SELECT room_id,layout_version,study_date AS date,slot,source,input_kind,media_ref
                   FROM monitoring_task WHERE task_id=%s AND status='PENDING'
                   AND source IN ('REPLAY','SIMULATED')""",
                (task_id,),
            )
            row = cur.fetchone()
            if not row:
                raise Fault(40901)
            return row

    def start(self, task_id: int, task: Task, model: str) -> int:
        with self.db.transaction() as cur:
            self.db.check_camera(cur, task)
            cur.execute(
                "UPDATE monitoring_task SET status='RUNNING' WHERE task_id=%s AND status='PENDING'",
                (task_id,),
            )
            if not cur.rowcount:
                raise Fault(40901)
            cur.execute(
                "INSERT INTO monitoring_session(task_id,camera_id,model_version) VALUES (%s,%s,%s)",
                (task_id, task.camera_id, model),
            )
            return cur.lastrowid

    def record(self, session: int, sample: Sample, seats: dict[str, Seat]):
        if sample.capture_time.utcoffset() is None:
            raise ValueError("采样时间需要包含时区")
        captured = sample.capture_time.astimezone(UTC).replace(tzinfo=None)
        rows = []
        for pos, seat in seats.items():
            obs = sample.observations.get(pos)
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
                    seat.state,
                    seat.valid,
                    seat.reason,
                    seat.state != "UNKNOWN",
                )
            )
        with self.db.transaction() as cur:
            cur.executemany(
                """INSERT INTO seat_observation
                   (session_id,sample_no,pos_id,frame_seq,media_ms,capture_time,
                    person_seen,item_seen,state,valid,reason,confirmed_at,publish_time)
                   VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,IF(%s,UTC_TIMESTAMP(3),NULL),UTC_TIMESTAMP(3))""",
                rows,
            )

    def finish(self, task_id: int, session: int, status: str):
        with self.db.transaction() as cur:
            cur.execute(
                "UPDATE monitoring_session SET ended_at=UTC_TIMESTAMP(3) WHERE session_id=%s", (session,)
            )
            cur.execute(
                "UPDATE monitoring_task SET status=%s WHERE task_id=%s AND status='RUNNING'",
                (status, task_id),
            )
