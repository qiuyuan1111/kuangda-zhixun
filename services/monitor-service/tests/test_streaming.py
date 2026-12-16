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


def test_outbox_retry():
    name = os.getenv("B_TEST_DATABASE")
    if not name:
        pytest.skip("需独立 B 库和 #136、#153 的适配器")
    assert name.startswith("campus_monitor_test_")
    from monitor.domain import Sample, SeatSequence
    from monitor.infrastructure.mysql import MySQL
    from monitor.provenance import Detection

    db = MySQL(
        dict(
            host="127.0.0.1",
            port=int(os.environ["B_TEST_PORT"]),
            user="monitor_test",
            password=os.environ["B_TEST_PASSWORD"],
            database=name,
        ),
        24,
    )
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
