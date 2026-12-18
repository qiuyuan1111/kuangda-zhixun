"""TC-B-009 同一素材跨模型版本复核。"""

import os
from datetime import UTC, datetime
from decimal import Decimal
from pathlib import Path

import pytest
import yaml


def test_internal_reference_not_a_seat_field():
    spec = Path(__file__).resolve().parents[3] / "contracts/openapi/module-b.yaml"
    schemas = yaml.safe_load(spec.read_text(encoding="utf-8-sig"))["components"]["schemas"]
    assert set(schemas["BSeat"]["properties"]) == {"posId", "valid", "state"}
    assert "modelVersion" in schemas["BFrame"]["required"]
    assert "mediaRef" not in schemas["BFrame"]["properties"]


def test_one_sample_tied_to_two_sessions():
    dbname = os.getenv("B_TEST_DATABASE")
    if not dbname:
        pytest.skip("需一次性 MySQL 和 #136、#153")
    assert dbname.startswith("campus_monitor_test_")
    from monitor.domain import Sample, SeatSequence, Task
    from monitor.infrastructure.mysql import MySQL
    from monitor.provenance import Detection, trace, traced_runs

    db = MySQL(
        dict(
            host="127.0.0.1",
            user="monitor_test",
            database=dbname,
            port=int(os.environ["B_TEST_PORT"]),
            password=os.environ["B_TEST_PASSWORD"],
        ),
        24,
    )
    runs = traced_runs(db)
    sessions = []
    for model, confidence in [("fixture-v1", 0.2), ("fixture-v2", 0.9)]:
        with db.transaction() as cur:
            cur.execute("""INSERT INTO monitoring_task(room_id,layout_version,study_date,slot,source,input_kind,media_ref)
                           VALUES('trace-room',2,'2026-01-01','S1','REPLAY','PHOTO','same_source')""")
            task_id = cur.lastrowid
        session = runs.start(task_id, Task(**runs.pending(task_id)), model)
        sessions.append(session)
        frame = Sample(
            0, 0, datetime(2026, 1, 1, tzinfo=UTC), None, {"P": Detection(False, True, confidence)}
        )
        runs.record(session, frame, SeatSequence(("P",), photo=True).accept(frame))
        runs.finish(task_id, session, "DONE")
    rows = [trace(db, "trace-room", 2, s, 0, "P") for s in sessions]
    assert len({r["media_ref"] for r in rows}) == 1
    assert [(r["model_version"], r["confidence"]) for r in rows] == [
        ("fixture-v1", Decimal("0.2000")),
        ("fixture-v2", Decimal("0.9000")),
    ]
    assert trace(db, "wrong-room", 2, sessions[0], 0, "P") is None
    assert trace(db, "trace-room", 2, sessions[1], 1, "P") is None
