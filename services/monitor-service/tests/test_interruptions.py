import os
from datetime import UTC, datetime, timedelta

import pytest

from monitor.interruptions import SessionGuard, expired


def test_expiry():
    start = datetime.now(UTC)
    assert not expired(start, start + timedelta(seconds=90))
    assert expired(start, start + timedelta(seconds=90, milliseconds=1))
    with pytest.raises(ValueError, match="时区"):
        expired(start, start.replace(tzinfo=None))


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


@pytest.mark.parametrize("reason", ["PAUSED", "STREAM_LOST", "INFERENCE_FAILED", "STALE"])
def test_recovery_waits_for_fresh_data(reason):
    db = isolated_db()
    d = pytest.importorskip("monitor.domain", exc_type=ModuleNotFoundError)
    pytest.importorskip("monitor.publishing", exc_type=ModuleNotFoundError)
    pytest.importorskip("monitor.provenance", exc_type=ModuleNotFoundError)
    session = open_session(db, "I-" + reason, "ic-" + reason)
    t = datetime.now(UTC).replace(microsecond=0) - timedelta(minutes=4)
    guard = SessionGuard(db, session, ("p",), t)

    def submit(n):
        at = t + timedelta(seconds=30 * n)
        sample = d.Sample(n, n * 750, at, n * 30000, {"p": d.Observation(True, False)})
        return guard.publish(sample, at)

    def state(msg):
        return msg["payload"]["seats"][0]["state"]

    assert state(submit(0)) == "UNKNOWN"
    assert state(submit(1)) == "OCCUPIED"
    assert submit(1) is None and submit(0) is None
    assert guard.tick(t + timedelta(seconds=120)) is None
    when = t + timedelta(seconds=121 if reason == "STALE" else 31)
    event = guard.interrupt(reason, when)
    assert event["eventType"] == "monitor.invalid"
    assert event["payload"]["type"] == reason
    assert event["payload"]["lastValidCaptureTime"] == (t + timedelta(seconds=30)).isoformat(
        timespec="milliseconds"
    ).replace("+00:00", "Z")
    assert not guard.interrupt(reason, when)
    assert not submit(2)
    with pytest.raises(ValueError):
        guard.recover(t)
    recovery = guard.recover(when + timedelta(seconds=1))
    assert recovery["aggregateVersion"] > event["aggregateVersion"]
    assert recovery["payload"]["occurredAt"] == event["payload"]["occurredAt"]
    assert "recoveredAt" in recovery["payload"]
    with db.transaction() as cur:
        cur.execute("SELECT invalidated_at FROM seat_current_state WHERE session_id=%s", (session,))
        assert cur.fetchone()["invalidated_at"] is not None
    assert not submit(1)
    n = 5 if reason == "STALE" else 2
    assert state(submit(n)) == "UNKNOWN"
    assert state(submit(n + 1)) == "OCCUPIED"
    with db.transaction() as cur:
        cur.execute("SELECT invalidated_at FROM seat_current_state WHERE session_id=%s", (session,))
        assert cur.fetchone()["invalidated_at"] is None
