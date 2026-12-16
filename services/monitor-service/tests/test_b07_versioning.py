"""TC-B-010 新版映射和旧版帧隔离。"""

import json
import os
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import uuid4

import pytest


def event():
    p = Path(__file__).resolve().parents[3] / "contracts/asyncapi/examples/layout_changed.json"
    return json.loads(p.read_text(encoding="utf-8-sig"))


def test_layout_event_carries_version_not_seats():
    e = event()
    assert e["sourceModule"] == "A"
    assert e["payload"] == {"roomId": e["aggregateKey"], "layoutVersion": e["aggregateVersion"]}


def grid(version, a, b):
    return dict(
        roomId="B07-test",
        layoutVersion=version,
        capacity=2,
        gridRows=1,
        gridCols=2,
        seats=[dict(posId=a, row=1, col=1, x=0.1, y=0.1), dict(posId=b, row=1, col=2, x=0.2, y=0.1)],
    )


def test_same_id_moves_and_new_pos_has_link():
    layout = pytest.importorskip("monitor.layout", reason="需要 #164", exc_type=ModuleNotFoundError)
    rules = pytest.importorskip("monitor.domain", reason="需要 #136", exc_type=ModuleNotFoundError)
    original = grid(1, "a", "b")
    new = grid(2, "b", "c")
    new["seats"][1]["prevPosId"] = "a"
    refs = layout.remap(original, new)
    assert refs == {"b": None, "c": "a"}
    det = layout.observations(
        refs, {"a": rules.Observation(False, True), "b": rules.Observation(False, False)}
    )
    seq = rules.SeatSequence(("b", "c"), False)
    observed = seq.accept(rules.Sample(0, 0, datetime.now(UTC), 0, det))
    assert not observed["b"].valid and observed["b"].state == "UNKNOWN"
    assert observed["c"].state == "RESERVED_BY_ITEM"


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


def test_old_history_kept_and_session_stopped():
    db = isolated_db()
    layout = pytest.importorskip("monitor.layout", exc_type=ModuleNotFoundError)
    rules = pytest.importorskip("monitor.domain", exc_type=ModuleNotFoundError)
    publishing = pytest.importorskip("monitor.publishing", exc_type=ModuleNotFoundError)
    trace = pytest.importorskip("monitor.provenance", exc_type=ModuleNotFoundError).trace
    active = grid(2, "a", "c")
    room = active["roomId"]
    session = open_session(db, room, "B07-cam")
    seq = rules.SeatSequence(("a", "b"), False)
    now = datetime.now(UTC) - timedelta(seconds=32)

    def submit(n):
        sample = rules.Sample(
            n,
            n * 750,
            now + timedelta(seconds=n * 30),
            n * 30000,
            {p: rules.Observation(False, False) for p in seq.positions},
        )
        return publishing.record_frame(db, session, sample, seq.accept(sample), seq.positions)

    assert submit(0)
    previous = trace(db, room, 1, session, 0, "a")
    assert previous is not None
    msg = event() | dict(
        aggregateKey=room, eventId=str(uuid4()), payload=dict(roomId=room, layoutVersion=2)
    )
    assert layout.consume_layout(db, msg, active)
    assert not layout.consume_layout(db, msg | dict(eventId=str(uuid4())), active)
    with pytest.raises(ValueError, match="会话无效"):
        submit(1)
    assert trace(db, room, 1, session, 0, "a") == previous
    assert trace(db, room, 2, session, 0, "a") is None
    with db.transaction() as cur:
        cur.execute(
            "SELECT layout_version,invalidated_at FROM seat_current_state WHERE room_id=%s", (room,)
        )
        rows = cur.fetchall()
        assert len(rows) == 2 and all(r["layout_version"] == 1 and r["invalidated_at"] for r in rows)
