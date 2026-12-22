"""仅访问 campus_monitor。并发同键由冻结迁移的 uk_b_idempotency 串行化。"""

import json
from contextlib import contextmanager
from datetime import UTC

import pymysql
from pymysql.cursors import DictCursor

from ..application import Submission
from ..domain import Fault, Task

_LOOKUP = """
    SELECT request_hash,response_body,expires_at <= UTC_TIMESTAMP(3) AS expired
    FROM idempotency_record
    WHERE caller_id=%s AND operation_id='IF-B-05' AND idempotency_key=%s
"""


def _existing(record, digest):
    if not record or record["expired"]:
        return None
    if record["request_hash"] != digest:
        raise Fault(40901)
    if record["response_body"] is not None:
        return json.loads(record["response_body"])
    return None


class MySQL:
    def __init__(self, config: dict, retention_hours: int):
        self.config = config
        if retention_hours <= 0:
            raise ValueError("幂等保留时长须为正数")
        self.retention_hours = retention_hours

    @contextmanager
    def transaction(self):
        try:
            with pymysql.connect(
                **self.config,
                charset="utf8mb4",
                autocommit=False,
                cursorclass=DictCursor,
                init_command="SET time_zone='+00:00', innodb_lock_wait_timeout=2",
                connect_timeout=2,
                read_timeout=3,
                write_timeout=3,
            ) as conn:
                try:
                    with conn.cursor() as cursor:
                        yield cursor
                    conn.commit()
                except Exception:
                    conn.rollback()
                    raise
        except pymysql.OperationalError as exc:
            if exc.args[0] in (1205, 1213, 2002, 2003, 2006, 2013):
                raise Fault(50301) from exc
            raise

    def check_ready(self) -> None:
        """使用运行账号核验当前帧及任务幂等表可读，不读取业务行。"""
        try:
            with self.transaction() as cur:
                cur.execute("SELECT room_id FROM seat_current_state LIMIT 0")
                cur.execute("SELECT caller_id FROM idempotency_record LIMIT 0")
        except (pymysql.MySQLError, OSError) as exc:
            raise Fault(50301) from exc

    def replay(self, submission: Submission) -> dict | None:
        with self.transaction() as cur:
            cur.execute(_LOOKUP, (submission.caller, submission.key))
            return _existing(cur.fetchone(), submission.digest)

    @staticmethod
    def check_camera(cur, task: Task):
        if task.camera_id is not None:
            cur.execute(
                "SELECT 1 FROM camera WHERE camera_id=%s AND room_id=%s AND enabled=1 FOR SHARE",
                (task.camera_id, task.room_id),
            )
            if not cur.fetchone():
                raise Fault(40301)

    def create(self, submission: Submission, task: Task) -> dict:
        identity = submission.caller, submission.key
        with self.transaction() as cur:
            # 两个请求都可能在事务前查不到回执。这里等待同键写入完成并重新读取。
            cur.execute(
                """INSERT INTO idempotency_record
                   (caller_id,operation_id,idempotency_key,request_hash,expires_at)
                   VALUES (%s,'IF-B-05',%s,%s,DATE_ADD(UTC_TIMESTAMP(3),INTERVAL %s HOUR))
                   ON DUPLICATE KEY UPDATE id=id""",
                (*identity, submission.digest, self.retention_hours),
            )
            cur.execute(_LOOKUP + " FOR UPDATE", identity)
            previous = _existing(cur.fetchone(), submission.digest)
            if previous is not None:
                return previous
            self.check_camera(cur, task)
            cur.execute(
                """INSERT INTO monitoring_task
                   (room_id,layout_version,study_date,slot,source,input_kind,media_ref)
                   VALUES (%s,%s,%s,%s,%s,%s,%s)""",
                (
                    task.room_id,
                    task.layout_version,
                    task.date,
                    task.slot,
                    task.source,
                    task.input_kind,
                    task.media_ref,
                ),
            )
            task_id = cur.lastrowid
            cur.execute("SELECT created_at FROM monitoring_task WHERE task_id=%s", (task_id,))
            created = cur.fetchone()["created_at"].replace(tzinfo=UTC)
            receipt = {
                "taskId": str(task_id),
                "roomId": task.room_id,
                "layoutVersion": task.layout_version,
                "status": "PENDING",
                "createdAt": created.isoformat(timespec="milliseconds").replace("+00:00", "Z"),
            }
            # 保存业务回执。每次重试的 traceId 由 HTTP 层独立生成。
            cur.execute(
                """UPDATE idempotency_record
                   SET request_hash=%s,response_status=200,response_body=%s,created_at=UTC_TIMESTAMP(3),
                       expires_at=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL %s HOUR)
                   WHERE caller_id=%s AND operation_id='IF-B-05' AND idempotency_key=%s""",
                (submission.digest, json.dumps(receipt), self.retention_hours, *identity),
            )
            return receipt
