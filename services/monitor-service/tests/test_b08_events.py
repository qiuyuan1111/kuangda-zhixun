"""TC-B-012。按消息契约检查 B 对 C、D、E 发布的失效及恢复通知。"""

import json
import os
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator, FormatChecker


def contract():
    folder = Path(__file__).resolve().parents[3] / "contracts/asyncapi"

    def read(kind):
        return json.loads((folder / kind / "monitor_invalid.json").read_text(encoding="utf-8-sig"))

    return Draft202012Validator(read("schemas"), format_checker=FormatChecker()), read("examples")


def test_example():
    validator, msg = contract()
    validator.validate(msg)
    assert msg["eventType"] == "monitor.invalid" and msg["sourceModule"] == "B"


def isolated_db():
    name = os.getenv("B_TEST_DATABASE", "")
    if not name.startswith("campus_monitor_test_"):
        pytest.skip("仅在隔离测试库中运行")
    adapter = pytest.importorskip(
        "monitor.infrastructure.mysql", reason="依赖 #136", exc_type=ModuleNotFoundError
    )
    return adapter.MySQL(
        dict(
            host="127.0.0.1",
            database=name,
            user="monitor_test",
            password=os.environ["B_TEST_PASSWORD"],
            port=int(os.environ["B_TEST_PORT"]),
        ),
        24,
    )


def open_session(db, room, camera, version=1):
    with db.transaction() as cur:
        cur.execute("INSERT INTO camera(camera_id,room_id) VALUES (%s,%s)", (camera, room))
        cur.execute(
            """INSERT INTO monitoring_task(room_id,layout_version,study_date,slot,source,input_kind,status)
                        VALUES (%s,%s,CURRENT_DATE(),'AM','LIVE','VIDEO','RUNNING')""",
            (room, version),
        )
        task = cur.lastrowid
        cur.execute(
            """INSERT INTO monitoring_session(task_id,camera_id,model_version,started_at)
                      VALUES (%s,%s,'test-model',UTC_TIMESTAMP(3)-INTERVAL 10 MINUTE)""",
            (task, camera),
        )
        return cur.lastrowid


def test_invalid_first_then_out_of_order_and_pause():
    db = isolated_db()
    rules = pytest.importorskip("monitor.domain", exc_type=ModuleNotFoundError)
    guard_type = pytest.importorskip("monitor.interruptions", exc_type=ModuleNotFoundError).SessionGuard
    pytest.importorskip("monitor.publishing", exc_type=ModuleNotFoundError)
    pytest.importorskip("monitor.provenance", exc_type=ModuleNotFoundError)
    session = open_session(db, "Check-B08", "cam-B08")
    validator, _ = contract()
    origin = datetime.now(UTC).replace(microsecond=0) - timedelta(minutes=5)

    def instant(s):
        return origin + timedelta(seconds=s)

    guard = guard_type(db, session, ("one",), origin)

    def submit(n, frame, s, delay=0):
        sample = rules.Sample(n, frame, instant(s), s * 1000, {"one": rules.Observation(True, False)})
        return guard.publish(sample, instant(s + delay))

    initial = guard.interrupt("STREAM_LOST", origin)
    assert initial["payload"]["lastValidCaptureTime"] is None
    resumed = guard.recover(instant(10))
    assert not guard.recover(instant(11))
    assert not submit(0, 0, 0)
    assert submit(1, 750, 30)["payload"]["seats"][0]["state"] == "UNKNOWN"
    assert not submit(2, 750, 60)
    assert not submit(1, 1500, 60)
    assert not submit(2, 1500, 29)
    assert submit(2, 1500, 60)["payload"]["seats"][0]["state"] == "OCCUPIED"
    assert not guard.interrupt("PAUSED", instant(50))
    assert not guard.tick(instant(150))
    invalid = guard.tick(instant(151))
    assert invalid["payload"]["type"] == "STALE"
    assert not guard.tick(instant(152))
    recovery = guard.recover(instant(155))
    assert not submit(3, 2250, 90)
    assert not submit(6, 4500, 180, 91)
    assert submit(6, 4500, 180)["payload"]["seats"][0]["state"] == "UNKNOWN"
    with db.transaction() as cur:
        cur.execute(
            """SELECT payload FROM monitoring_event WHERE session_id=%s AND event_type!='STATE_PUBLISHED'
                      ORDER BY event_id""",
            (session,),
        )
        bodies = [json.loads(r["payload"]) for r in cur.fetchall()]
        assert bodies == [initial, resumed, invalid, recovery]
        for msg in bodies:
            validator.validate(msg)
        cur.execute(
            "SELECT sample_no FROM seat_observation WHERE session_id=%s ORDER BY sample_no", (session,)
        )
        assert [r["sample_no"] for r in cur.fetchall()] == [1, 2, 6]
