"""B-07。新版本只继承能确认的空间对应关系。"""

import json
import os
from pathlib import Path

import pytest

from monitor.layout import consume_layout, observations, remap


def grid(v, *ids):
    return dict(
        roomId="R001",
        layoutVersion=v,
        capacity=len(ids),
        gridRows=1,
        gridCols=len(ids),
        seats=[dict(posId=pos, row=1, col=i, x=i / 10, y=0.5) for i, pos in enumerate(ids, 1)],
    )


def test_partial_mapping():
    orig = grid(1, "a", "b", "c")
    current = grid(2, "a", "d", "new")
    current["seats"][1]["prevPosId"] = "c"
    mapping = remap(orig, current)
    assert mapping == {"a": "a", "d": "c", "new": None}
    assert observations(mapping, {"a": 1, "b": 2, "c": 3}) == {"a": 1, "d": 3}
    assert orig == grid(1, "a", "b", "c")


def test_ambiguous_or_skipped():
    orig = grid(1, "a", "b")
    current = grid(2, "a", "d")
    current["seats"][1]["prevPosId"] = "a"
    assert remap(orig, current) == {"a": None, "d": None}
    assert remap(orig, grid(3, "a", "b")) == {"a": None, "b": None}
    assert remap(orig, grid(2, "b", "a")) == {"a": None, "b": None}


@pytest.mark.parametrize(
    "change", [{"roomId": "other"}, {"capacity": 2}, {"layoutVersion": 1}, {"gridCols": 0}]
)
def test_rejected(change):
    with pytest.raises(ValueError):
        remap(grid(1, "a"), grid(2, "a") | change)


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


def test_inbox_and_retirement():
    db = isolated_db()
    event = json.loads(
        (
            Path(__file__).resolve().parents[3] / "contracts/asyncapi/examples/layout_changed.json"
        ).read_text(encoding="utf-8-sig")
    )
    with db.transaction() as cur:
        ids = []
        for room, v in (("R001", 1), ("R001", 2), ("B07-other", 1)):
            cur.execute(
                """INSERT INTO monitoring_task(room_id,layout_version,study_date,slot,source,input_kind,status)
            VALUES(%s,%s,CURRENT_DATE(),'AM','LIVE','VIDEO','RUNNING')""",
                (room, v),
            )
            ids.append(cur.lastrowid)
    current = grid(2, "new")
    assert consume_layout(db, event, current)
    assert not consume_layout(db, event, current)
    assert not consume_layout(db, event, grid(3, "next"))
    with db.transaction() as cur:
        cur.execute(
            "SELECT status FROM monitoring_task WHERE task_id IN %s ORDER BY task_id", (tuple(ids),)
        )
        assert [row["status"] for row in cur.fetchall()] == ["STOPPED", "RUNNING", "RUNNING"]
        cur.execute("SELECT COUNT(*) AS n FROM inbox_event WHERE event_id=%s", (event["eventId"],))
        assert cur.fetchone()["n"] == 1
