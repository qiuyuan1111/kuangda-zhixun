"""仅允许在一次性本机 MySQL 测试库运行，先执行 B 的三份冻结迁移。"""

import asyncio
import os
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import jsonschema
import pytest

from monitor.api import PATH
from monitor.domain import Fault, Observation, Sample
from monitor.infrastructure.mysql import MySQL
from monitor.infrastructure.observations import TestRuns as Runs
from monitor.readback import FrameReader, Window
from monitor.worker import run_test

pytestmark = pytest.mark.anyio


@pytest.fixture(scope="module")
def db():
    name = os.getenv("B_TEST_DATABASE", "")
    if not name:
        pytest.skip("未配置独立 MySQL 测试库")
    if not name.startswith("campus_monitor_test_"):
        pytest.fail("拒绝在正式库运行")
    store = MySQL(
        dict(
            host="127.0.0.1",
            user="monitor_test",
            password=os.environ["B_TEST_PASSWORD"],
            database=name,
            port=int(os.environ["B_TEST_PORT"]),
        ),
        retention_hours=24,
    )
    with store.transaction() as cur:
        cur.execute("INSERT INTO camera(camera_id,room_id) VALUES ('CAM-01','B3-B101')")
    return store


@pytest.fixture
async def client(db, api_for):
    async with api_for(db) as api:
        yield api


def counts(db):
    with db.transaction() as cur:
        cur.execute("""SELECT (SELECT COUNT(*) FROM monitoring_task) AS tasks,
                     (SELECT COUNT(*) FROM idempotency_record) AS receipts""")
        result = cur.fetchone()
        return result["tasks"], result["receipts"]


async def test_replay(client, db, examples, headers, upstream, contract):
    before = counts(db)
    first = await client.post(PATH, json=examples["video"], headers=headers)
    assert first.status_code == 200, first.text
    schema = contract["components"]["schemas"]["BTaskReceiptResponse"]
    jsonschema.validate(
        first.json(),
        {**schema, "components": contract["components"]},
        format_checker=jsonschema.FormatChecker(),
    )
    upstream["items"][0]["eligibility"] = "UNAVAILABLE"
    trace = str(uuid4())
    again = await client.post(
        PATH, json=dict(reversed(examples["video"].items())), headers=headers | {"X-Trace-Id": trace}
    )
    assert first.json()["data"] == again.json()["data"]
    assert again.headers["X-Trace-Id"] == again.json()["traceId"] == trace != first.json()["traceId"]
    conflict = await client.post(PATH, json=examples["video"] | {"mediaRef": "other"}, headers=headers)
    assert conflict.status_code == 409 and conflict.json()["code"] == 40901
    assert counts(db) == (before[0] + 1, before[1] + 1)


async def test_20_concurrent_requests_create_one_task(client, db, headers, examples):
    before = counts(db)
    responses = await asyncio.gather(
        *(client.post(PATH, json=examples["video"], headers=headers) for _ in range(20))
    )
    assert [r.status_code for r in responses] == [200] * 20
    assert len({r.json()["data"]["taskId"] for r in responses}) == 1
    assert len({r.headers["X-Trace-Id"] for r in responses}) == 20
    assert counts(db) == (before[0] + 1, before[1] + 1)


async def test_atomic_rollback(client, db, examples, headers, monkeypatch):
    import pymysql

    original = pymysql.cursors.DictCursor.execute

    def failed_save(self, sql, *args, **kwargs):
        if sql.strip().startswith("UPDATE idempotency_record"):
            raise RuntimeError("injected after task insert")
        return original(self, sql, *args, **kwargs)

    before = counts(db)
    with monkeypatch.context() as patch:
        patch.setattr(pymysql.cursors.DictCursor, "execute", failed_save)
        response = await client.post(PATH, json=examples["video"], headers=headers)
    assert response.status_code == 500 and response.json()["code"] == 50001
    assert "injected" not in response.text
    assert counts(db) == before
    assert (await client.post(PATH, json=examples["video"], headers=headers)).status_code == 200
    assert counts(db) == (before[0] + 1, before[1] + 1)


async def test_disabled_camera_rollback(client, db, examples, headers):
    before = counts(db)
    try:
        with db.transaction() as cur:
            cur.execute("UPDATE camera SET enabled=0 WHERE camera_id='CAM-01'")
        assert (await client.post(PATH, json=examples["video"], headers=headers)).json()["code"] == 40301
        assert counts(db) == before
    finally:
        with db.transaction() as cur:
            cur.execute("UPDATE camera SET enabled=1 WHERE camera_id='CAM-01'")


@pytest.mark.parametrize("kind", ["photo", "video", "sequence"])
async def test_worker(client, db, examples, headers, resources, actor, kind):
    result = await client.post(PATH, json=examples[kind], headers=headers)
    assert result.status_code == 200
    task_id = int(result.json()["data"]["taskId"])
    start = datetime(2024, 1, 1, tzinfo=UTC)
    samples = [
        Sample(
            n,
            n * 750,
            start + timedelta(seconds=n * 30),
            n * 30000,
            {
                "P1": Observation(True, False),
                "P2": Observation(False, True),
                "P3": Observation(False, False),
            },
        )
        for n in range(2)
    ]
    runs = Runs(db)
    run_test(runs, resources, actor.media, task_id, "test-detector", samples)
    with pytest.raises(Fault, match="40901"):
        run_test(runs, resources, actor.media, task_id, "test-detector", samples)
    with db.transaction() as cur:
        cur.execute(
            """SELECT t.status,s.camera_id,o.capture_time,o.state,o.valid
                       FROM monitoring_task t JOIN monitoring_session s USING (task_id)
                       JOIN seat_observation o USING (session_id) WHERE t.task_id=%s
                       ORDER BY o.sample_no,o.pos_id""",
            (task_id,),
        )
        rows = cur.fetchall()
        assert all(r["status"] == "DONE" for r in rows)
        assert [r["state"] for r in rows[1:4]] == ["RESERVED_BY_ITEM", "AVAILABLE", "UNKNOWN"]
        assert not rows[3]["valid"]
        if kind == "photo":
            assert len(rows) == 4 and rows[0]["state"] == "OCCUPIED" and rows[0]["camera_id"] is None
            assert rows[0]["capture_time"] == datetime(2023, 1, 1)
        else:
            assert len(rows) == 8 and rows[0]["state"] == "UNKNOWN" and rows[4]["state"] == "OCCUPIED"
            assert rows[0]["camera_id"] == "CAM-01"
        # 同库其他日常监测任务可能已有状态，测试会话不应成为任何座位的当前来源。
        cur.execute(
            """SELECT COUNT(*) AS n FROM seat_current_state c
               JOIN monitoring_session s ON s.session_id=c.session_id
               WHERE s.task_id=%s""",
            (task_id,),
        )
        assert cur.fetchone()["n"] == 0
        cur.execute(
            """SELECT COUNT(*) AS n FROM monitoring_event e
               JOIN monitoring_session s USING(session_id) WHERE s.task_id=%s""",
            (task_id,),
        )
        assert cur.fetchone()["n"] == 0

    if kind == "video":
        page = FrameReader(db).history("B3-B101", Window.parse({"at": start.isoformat()}))
        assert page["total"] == 1
        frame = page["items"][0]
        assert frame["source"] == "REPLAY" and frame["cameraId"] == "CAM-01"
        assert len(frame["seats"]) == 4


async def test_expired_key_allows_new_submission(client, db, examples, headers):
    first = await client.post(PATH, json=examples["video"], headers=headers)
    with db.transaction() as cur:
        cur.execute(
            """UPDATE idempotency_record SET created_at=UTC_TIMESTAMP(3)-INTERVAL 2 HOUR,
                    expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 HOUR WHERE idempotency_key=%s""",
            (headers["Idempotency-Key"],),
        )
    repeat = await client.post(PATH, json=examples["video"], headers=headers)
    assert repeat.json()["data"]["taskId"] != first.json()["data"]["taskId"]


async def test_failure_isolated(client, db, examples, headers, resources, actor):
    receipt = await client.post(PATH, json=examples["video"], headers=headers)
    task_id = int(receipt.json()["data"]["taskId"])
    with pytest.raises(ValueError, match="没有采样"):
        run_test(Runs(db), resources, actor.media, task_id, "test-detector", [])
    with db.transaction() as cur:
        cur.execute(
            """SELECT t.status, s.ended_at FROM monitoring_task t
            JOIN monitoring_session s USING(task_id) WHERE task_id=%s""",
            (task_id,),
        )
        row = cur.fetchone()
        assert row["status"] == "FAILED" and row["ended_at"] is not None
