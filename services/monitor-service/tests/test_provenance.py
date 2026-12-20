import os
from datetime import UTC, datetime
from decimal import Decimal

import pytest

from monitor.provenance import Detection, score, trace, traced_runs


@pytest.mark.parametrize("value", [-1, 1.0001, True, float("inf"), float("nan")])
def test_invalid_detector_score(value):
    with pytest.raises(ValueError):
        score(value)


def test_detector_precision():
    assert score(0) == 0 and score(1) == 1 and score(0.12346) == Decimal("0.1235")
    assert score(None) is None and Detection.failed().confidence is None


def test_mysql_provenance():
    name = os.getenv("B_TEST_DATABASE")
    if not name:
        pytest.skip("需独立 MySQL 库与 #136 适配器")
    assert name.startswith("campus_monitor_test_")
    from monitor.domain import Sample, SeatSequence, Task
    from monitor.infrastructure.mysql import MySQL

    db = MySQL(
        dict(
            host="127.0.0.1",
            user="monitor_test",
            database=name,
            password=os.environ["B_TEST_PASSWORD"],
            port=int(os.environ["B_TEST_PORT"]),
        ),
        24,
    )
    with db.transaction() as cur:
        cur.execute("""INSERT INTO monitoring_task(room_id,layout_version,study_date,slot,source,input_kind,media_ref)
                        VALUES('R',1,'2026-01-01','S1','REPLAY','PHOTO','registered_example')""")
        task_id = cur.lastrowid
    runs = traced_runs(db)
    session = runs.start(task_id, Task(**runs.pending(task_id)), "model-test")
    sample = Sample(
        0,
        0,
        datetime(2026, 1, 1, tzinfo=UTC),
        None,
        {"x": Detection(False, True, 0.96782), "y": Detection.failed()},
    )
    runs.record(session, sample, SeatSequence(("x", "y"), photo=True).accept(sample))
    runs.finish(task_id, session, "DONE")
    good = trace(db, "R", 1, session, 0, "x")
    assert good["model_version"] == "model-test" and good["confidence"] == Decimal(".9678")
    assert good["media_ref"] == "registered_example" and good["state"] == "RESERVED_BY_ITEM"
    assert trace(db, "R", 2, session, 0, "x") is None
    failed = trace(db, "R", 1, session, 0, "y")
    assert not failed["valid"] and failed["state"] == "UNKNOWN" and failed["confidence"] is None
