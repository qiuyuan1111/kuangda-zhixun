"""十路定时点、单路故障隔离、真实事务和重试。无真实 broker 依赖。"""

import json
import os
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import Mock

import jsonschema
import pytest

from monitor.publishing import STATE_TOPIC, deliver, record_frame
from monitor.streaming import SourceFrame, run_channels


def test_ten_independent_timelines():
    seen = {k: [] for k in range(10)}

    def receive(cam, n, when, frame):
        seen[cam].append((n, when, frame.seq))

    jobs = {cam: lambda: (SourceFrame(n * 750, n * 30000, None) for n in range(20)) for cam in seen}
    assert run_channels(jobs, receive, paced=False) == dict.fromkeys(seen, 20)
    for samples in seen.values():
        assert samples[-1][1] - samples[0][1] == timedelta(seconds=570)
        assert samples[-1][2] == 14250


def test_one_repeated_frame_does_not_stop_other_channels():
    results = run_channels(
        {
            "a": lambda: [SourceFrame(0, 0, None)] * 2,
            **{k: lambda: [SourceFrame(1, 0, None)] for k in range(9)},
        },
        lambda *args: None,
        paced=False,
    )
    assert isinstance(results["a"], ValueError) and all(results[k] == 1 for k in range(9))


def isolated_database():
    name = os.getenv("B_TEST_DATABASE")
    if not name:
        pytest.skip("需独立 B 库和 #136、#153 的适配器")
    assert name.startswith("campus_monitor_test_")
    from monitor.infrastructure.mysql import MySQL

    return MySQL(
        dict(
            host="127.0.0.1",
            port=int(os.environ["B_TEST_PORT"]),
            user="monitor_test",
            password=os.environ["B_TEST_PASSWORD"],
            database=name,
        ),
        24,
    )


def test_outbox_retry():
    db = isolated_database()
    from monitor.domain import Sample, SeatSequence
    from monitor.provenance import Detection

    with db.transaction() as cur:
        cur.execute("INSERT INTO camera(camera_id,room_id) VALUES ('SP','SP')")
        cur.execute("""INSERT INTO monitoring_task(room_id,layout_version,study_date,slot,source,input_kind,status)
                       VALUES('SP',1,'2026-01-01','S1','LIVE','VIDEO','RUNNING')""")
        cur.execute(
            "INSERT INTO monitoring_session(task_id,camera_id,model_version) VALUES(%s,'SP','m')",
            (cur.lastrowid,),
        )
        sid = cur.lastrowid
    flow = SeatSequence(("P",), photo=False)
    for i in range(2):
        s = Sample(
            i,
            750 * i,
            datetime(2026, 1, 1, tzinfo=UTC) + timedelta(seconds=i * 30),
            i * 30000,
            {"P": Detection(True, False, 0.9)},
        )
        seats = flow.accept(s)
        event = record_frame(db, sid, s, seats, ("P",))
        assert record_frame(db, sid, s, seats, ("P",)) is None
        assert event["payload"]["seats"][0]["state"] == ("UNKNOWN" if i == 0 else "OCCUPIED")
    schema = Path(__file__).resolve().parents[3] / "contracts/asyncapi/schemas/seat_state_published.json"
    jsonschema.validate(event, json.loads(schema.read_text(encoding="utf-8-sig")))
    producer = Mock()
    producer.send.return_value.get.side_effect = [TimeoutError(), True]
    with pytest.raises(TimeoutError):
        deliver(db, producer, event["eventId"])
    assert deliver(db, producer, event["eventId"])
    assert not deliver(db, producer, event["eventId"])
    first, second = producer.send.call_args_list
    assert first == second and first.args == (STATE_TOPIC,)
    assert json.loads(first.kwargs["value"]) == event and first.kwargs["key"] == b"SP"
    with db.transaction() as cur:
        cur.execute("SELECT sample_no FROM seat_current_state WHERE room_id='SP'")
        assert cur.fetchone()["sample_no"] == 1


class VirtualClock:
    """用同一时钟模拟可中断等待和零耗时发布。"""

    def __init__(self, stop_at=None):
        self.origin = datetime(2026, 1, 1, tzinfo=UTC)
        self.now = self.origin
        self.stop_at = stop_at
        self.stopped = False

    def is_set(self):
        return self.stopped

    def wait(self, seconds):
        self.now += timedelta(seconds=seconds)
        if self.stop_at is not None and self.now >= self.origin + timedelta(milliseconds=self.stop_at):
            self.stopped = True
        return self.stopped

    def __call__(self):
        return self.now


def offset_frames():
    yield SourceFrame(0, 0, None)
    yield SourceFrame(751, 30029, None)
    yield SourceFrame(1501, 60029, None)


def test_pacing_preserves_pts_and_never_returns_future_frames():
    clock = VirtualClock()
    offsets = []

    def callback(camera, n, captured, frame):
        assert captured <= clock.now
        assert captured == clock.origin + timedelta(milliseconds=frame.media_ms)
        offsets.append((clock.now - clock.origin).total_seconds())

    result = run_channels({"t": offset_frames}, callback, stop=clock, clock=clock)
    assert result == {"t": 3}
    assert offsets == [0, 30.029, 60.029]


def test_cancel_during_offset_wait_and_empty_channel():
    clock = VirtualClock(stop_at=30029)
    sent = []

    def on_frame(camera, n, *_):
        sent.append(n)

    assert run_channels({"t": offset_frames}, on_frame, stop=clock, clock=clock) == {"t": 1}
    assert sent == [0]
    assert run_channels({"empty": lambda: []}, on_frame) == {"empty": 0}


def test_offset_frames_through_processor_to_mysql():
    db = isolated_database()
    from monitor.domain import SeatSequence
    from monitor.provenance import Detection

    from monitor.streaming import processor

    clock = VirtualClock()
    with db.transaction() as cur:
        cur.execute("INSERT INTO camera(camera_id,room_id) VALUES ('offset-cam','offset-room')")
        cur.execute("""INSERT INTO monitoring_task(room_id,layout_version,study_date,slot,source,input_kind,media_ref,status)
            VALUES('offset-room',1,'2026-01-01','S1','REPLAY','VIDEO','local-test','RUNNING')""")
        cur.execute(
            """INSERT INTO monitoring_session(task_id,camera_id,model_version,started_at)
                    VALUES(%s,'offset-cam','test',%s)""",
            (cur.lastrowid, clock.origin.replace(tzinfo=None)),
        )
        sid = cur.lastrowid
    seq = SeatSequence(("P",), False)
    events = []

    def publish(sample, seats):
        events.append(record_frame(db, sid, sample, seats, seq.positions, clock=clock))

    def detect(camera, image):
        return {"P": Detection(True, False, 0.9)}

    callback = processor(seq, detect, publish)
    result = run_channels({"offset-cam": offset_frames}, callback, stop=clock, clock=clock)
    assert result == {"offset-cam": 3}
    assert [e["payload"]["seats"][0]["state"] for e in events] == ["UNKNOWN", "OCCUPIED", "OCCUPIED"]
    with db.transaction() as cur:
        cur.execute(
            """SELECT media_ms,frame_seq,capture_time,publish_time FROM seat_observation
                     WHERE session_id=%s ORDER BY sample_no""",
            (sid,),
        )
        rows = cur.fetchall()
        assert [(r["frame_seq"], r["media_ms"]) for r in rows] == [(0, 0), (751, 30029), (1501, 60029)]
        for r, e in zip(rows, events, strict=True):
            target = clock.origin + timedelta(milliseconds=r["media_ms"])
            assert r["capture_time"] == r["publish_time"] == target.replace(tzinfo=None)
            assert datetime.fromisoformat(e["payload"]["captureTime"]) == target
            assert datetime.fromisoformat(e["payload"]["publishTime"]) == target
