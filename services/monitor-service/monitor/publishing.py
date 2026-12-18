"""B-06 正常监测发布。使用同一事务写观测、当前指针和已冻结的事件快照。"""

import json
from datetime import UTC, datetime
from uuid import uuid4

STATE_TOPIC = "campus.seat.state.published.v1"


def stamp(t):
    if t.utcoffset() is None:
        raise ValueError("时间缺少时区")
    return t.astimezone(UTC).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def enqueue(cur, session, event_type, when, body, *, number=None, seq=None, last=None, recovered=None):
    """调用者已取得机位锁。库内递增流水作版本水位，eventId 始终用独立 UUID。"""
    event_id, trace_id = str(uuid4()), str(uuid4())

    def utc(value):
        return value.astimezone(UTC).replace(tzinfo=None) if value is not None else None

    cur.execute(
        """INSERT INTO monitoring_event
        (session_id,event_type,sample_no,frame_seq,occurred_at,trace_id,event_uuid,last_valid_capture_time,recovered_at)
        VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
        (session, event_type, number, seq, utc(when), trace_id, event_id, utc(last), utc(recovered)),
    )
    version = cur.lastrowid
    msg = dict(
        eventId=event_id,
        eventType="seat.state.published" if event_type == "STATE_PUBLISHED" else "monitor.invalid",
        schemaVersion=1,
        sourceModule="B",
        aggregateKey=body["roomId"] + ":" + body["cameraId"],
        aggregateVersion=version,
        occurredAt=stamp(when),
        traceId=trace_id,
        payload=body,
    )
    cur.execute("UPDATE monitoring_event SET payload=%s WHERE event_id=%s", (json.dumps(msg), version))
    return msg


def record_frame(db, session, sample, seats, positions, *, clock=lambda: datetime.now(UTC)):
    from .provenance import save_observations

    if not positions or len(positions) != len(seats) or set(positions) != set(seats):
        raise ValueError("观测位置与 A 布局不一致")
    with db.transaction() as cur:
        cur.execute(
            """SELECT t.room_id,t.layout_version,t.source,s.camera_id,s.model_version
                    FROM monitoring_session s JOIN monitoring_task t USING(task_id)
                    JOIN camera c ON c.camera_id=s.camera_id AND c.room_id=t.room_id
                    WHERE s.session_id=%s AND c.enabled=1 AND s.ended_at IS NULL AND t.status='RUNNING'
                    FOR UPDATE""",
            (session,),
        )
        info = cur.fetchone()
        if not info:
            raise ValueError("监测会话无效")
        room, layout = info["room_id"], info["layout_version"]
        cur.execute(
            """SELECT o.session_id,o.sample_no,o.frame_seq,o.capture_time
                      FROM seat_current_state c JOIN seat_observation o USING(session_id,sample_no,pos_id)
                      WHERE c.room_id=%s AND c.layout_version=%s
                      ORDER BY o.capture_time DESC LIMIT 1 FOR UPDATE""",
            (room, layout),
        )
        last = cur.fetchone()
        if last and (
            last["capture_time"].replace(tzinfo=UTC) >= sample.capture_time
            or session < last["session_id"]
            or (
                session == last["session_id"]
                and (sample.number <= last["sample_no"] or sample.frame_seq <= last["frame_seq"])
            )
        ):
            return None
        now = clock()
        save_observations(cur, session, sample, seats, now)
        cur.execute(
            """INSERT INTO seat_current_state(room_id,layout_version,pos_id,session_id,sample_no)
                    SELECT %s,%s,pos_id,session_id,sample_no FROM seat_observation
                    WHERE session_id=%s AND sample_no=%s
                    ON DUPLICATE KEY UPDATE session_id=%s,sample_no=%s,invalidated_at=NULL""",
            (room, layout, session, sample.number, session, sample.number),
        )
        data = dict(
            roomId=room,
            layoutVersion=layout,
            cameraId=info["camera_id"],
            sessionId=str(session),
            captureTime=stamp(sample.capture_time),
            publishTime=stamp(now),
            source=info["source"],
            modelVersion=info["model_version"],
            seats=[seats[p].as_payload(p) for p in positions],
        )
        return enqueue(
            cur, session, "STATE_PUBLISHED", now, data, number=sample.number, seq=sample.frame_seq
        )


def deliver(db, producer, event_id):
    """仅发送已提交的快照。等待 broker 确认时不持有数据库连接或行锁。"""
    with db.transaction() as cur:
        cur.execute(
            """SELECT payload FROM monitoring_event WHERE event_uuid=%s
                       AND sent_at IS NULL AND payload IS NOT NULL""",
            (event_id,),
        )
        row = cur.fetchone()
    if not row:
        return False
    msg = json.loads(row["payload"])
    if msg["eventId"] != event_id:
        raise ValueError("快照与事件不一致")
    topic = {"seat.state.published": STATE_TOPIC, "monitor.invalid": "campus.monitor.invalid.v1"}[
        msg["eventType"]
    ]
    producer.send(
        topic,
        key=msg["payload"]["roomId"].encode(),
        value=json.dumps(msg).encode(),
        headers=[("traceId", msg["traceId"].encode())],
    ).get(timeout=3)
    with db.transaction() as cur:
        cur.execute(
            "UPDATE monitoring_event SET sent_at=UTC_TIMESTAMP(3) WHERE event_uuid=%s AND sent_at IS NULL",
            (event_id,),
        )
    return True
