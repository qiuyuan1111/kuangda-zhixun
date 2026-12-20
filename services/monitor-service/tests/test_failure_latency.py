"""TN-B-006 从适配器抛出异常至另一连接可读失效标记的实测值。"""

import os
from datetime import UTC, datetime, timedelta
from time import perf_counter_ns
from unittest.mock import Mock

import pytest

from monitor.supervision import guarded_detector, guarded_source


def test_eof_and_close_are_not_failures():
    guard = Mock()
    assert list(guarded_source(lambda: [], guard)()) == []
    source = guarded_source(lambda: iter([1, 2]), guard)()
    assert next(source) == 1
    source.close()
    assert guarded_detector(lambda cam, img: img, guard)("test", 23) == 23
    guard.interrupt.assert_not_called()


def test_error_propagation():
    guard = Mock()
    when = datetime.now(UTC)

    def fail():
        raise OSError("device")

    with pytest.raises(OSError, match="device"):
        list(guarded_source(fail, guard, clock=lambda: when)())
    guard.interrupt.assert_called_once_with("STREAM_LOST", when)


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


@pytest.mark.parametrize("reason", ["STREAM_LOST", "INFERENCE_FAILED"])
def test_failure_to_visible(reason):
    db = isolated_db()
    d = pytest.importorskip("monitor.domain", exc_type=ModuleNotFoundError)
    g = pytest.importorskip("monitor.interruptions", exc_type=ModuleNotFoundError)
    pytest.importorskip("monitor.publishing", exc_type=ModuleNotFoundError)
    pytest.importorskip("monitor.provenance", exc_type=ModuleNotFoundError)
    session = open_session(db, "TN6-" + reason, "TN6-cam-" + reason)
    t = datetime.now(UTC) - timedelta(seconds=2)
    guard = g.SessionGuard(db, session, ("p",), t)
    sample = d.Sample(0, 0, t, 0, {"p": d.Observation(False, False)})
    assert guard.publish(sample, t)["payload"]["seats"][0]["state"] == "AVAILABLE"
    start = None

    def fail(*args):
        nonlocal start
        start = perf_counter_ns()
        raise OSError("injected")

    def stopped():
        yield 1
        fail()

    with pytest.raises(OSError, match="injected"):
        if reason == "STREAM_LOST":
            list(guarded_source(stopped, guard)())
        else:
            guarded_detector(fail, guard)("test", None)
    with db.transaction() as cur:
        cur.execute("SELECT invalidated_at FROM seat_current_state WHERE session_id=%s", (session,))
        assert cur.fetchone()["invalidated_at"] is not None
        ms = (perf_counter_ns() - start) / 1e6
    print(f"{reason} {ms:.3f} ms")
    assert guard.fault[0] == reason and ms <= 5000
