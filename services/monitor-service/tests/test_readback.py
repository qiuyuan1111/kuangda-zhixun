"""B-02 读回边界。使用注入的服务身份与 A 资格，并单独在 MySQL 上验证查询。"""

import asyncio
import json
import os
from datetime import timedelta
from unittest.mock import Mock
from uuid import uuid4

import httpx
import pytest
from fastapi import FastAPI

from monitor.readback import (
    FrameReader,
    Layout,
    ReadError,
    Window,
    _frames,
    instant,
    read_router,
    snapshot,
)

T0 = "2026-01-01T00:00:00.000Z"
LAYOUT = Layout(3, tuple(str(i) for i in range(137)))
FRAME = dict(
    roomId="R",
    cameraId="CAM",
    layoutVersion=3,
    source="SIMULATED",
    sessionId="1",
    modelVersion="v1",
    captureTime=T0,
    publishTime=T0,
    seats=[dict(posId=p, state="AVAILABLE", valid=True) for p in LAYOUT.positions],
)


def test_default_expiry_and_invalidated():
    now = instant(T0) + timedelta(seconds=90)
    assert snapshot(FRAME, LAYOUT, False, now) == FRAME
    for invalid, delta in [(True, 0), (False, 1)]:
        view = snapshot(FRAME, LAYOUT, invalid, now + timedelta(milliseconds=delta))
        assert view["captureTime"] == T0 and len(view["seats"]) == 137
        assert all(not s["valid"] and s["state"] == "UNKNOWN" for s in view["seats"])
    assert FRAME["seats"][0]["valid"]


def test_latest_rejects_replay_even_with_a_fresh_capture():
    with pytest.raises(ReadError, match="40401"):
        snapshot({**FRAME, "source": "REPLAY"}, LAYOUT, False, instant(T0))


def test_legacy_replay_uses_last_seat_write_time_only_for_matching_capture():
    captured = instant(T0).replace(tzinfo=None)
    row = dict(
        session_id=1,
        sample_no=0,
        room_id="R",
        layout_version=3,
        camera_id="CAM",
        model_version="v1",
        source="REPLAY",
        pos_id="P1",
        state="AVAILABLE",
        valid=True,
        capture_time=captured,
        publish_time=captured,
    )
    last = row | {"pos_id": "P2", "publish_time": captured + timedelta(milliseconds=2)}
    assert _frames([last, row])[0]["publishTime"] == "2026-01-01T00:00:00.002Z"
    with pytest.raises(ReadError, match="50301"):
        _frames([row, last | {"capture_time": last["publish_time"]}])
    with pytest.raises(ReadError, match="50301"):
        _frames([r | {"source": "SIMULATED"} for r in (row, last)])


@pytest.mark.parametrize(
    "params",
    [
        {},
        {"at": T0, "from": T0},
        {"from": T0},
        {"from": T0, "to": T0},
        {"at": "2026-01-01T00:00:00"},
        {"at": T0, "pageSize": "101"},
        {"at": T0, "page": "0"},
    ],
)
def test_bad_window(params):
    with pytest.raises(ReadError, match="40001"):
        Window.parse(params)


def test_service_scope_and_missing():
    reader = Mock()
    reader.current.return_value = (FRAME, False)
    reader.history.return_value = {"page": 1, "pageSize": 20, "items": [], "total": 0}
    active = Mock(return_value=LAYOUT)
    authorize = Mock(return_value="SERVICE_C")
    app = FastAPI()
    app.include_router(read_router(reader, authorize, active, clock=lambda: instant(T0)))

    async def exercise():
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app), base_url="http://b/api/v1/monitor/rooms/R/states/"
        ) as client:
            assert (await client.get("latest")).status_code == 401
            client.headers["Authorization"] = "Bearer " + str(uuid4())
            assert (await client.get("latest")).json()["data"] == FRAME
            assert (await client.get("history", params={"at": T0})).status_code == 403
            reader.current.return_value = (None, False)
            assert (await client.get("latest")).status_code == 404
            active.side_effect = ReadError(40302)
            assert (await client.get("latest")).json()["code"] == 40302
            authorize.return_value = "SERVICE_E"
            assert (await client.get("latest")).status_code == 403
            assert (await client.get("history", params={"at": T0})).json()["data"]["items"] == []

    asyncio.run(exercise())


def test_mysql_complete_frames_and_history():
    name = os.getenv("B_TEST_DATABASE", "")
    if not name:
        pytest.skip("需要独立 MySQL 验证库和 #136 的数据库适配器")
    assert name.startswith("campus_monitor_test_")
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
        cur.execute("INSERT INTO camera(camera_id,room_id) VALUES('CAM','R')")
        cur.execute("""INSERT INTO monitoring_task(room_id,layout_version,study_date,slot,source,input_kind,media_ref)
            VALUES('R',3,'2026-01-01','S1','SIMULATED','SEQUENCE','test')""")
        cur.execute(
            "INSERT INTO monitoring_session(task_id,camera_id,model_version) VALUES(%s,'CAM','v1')",
            (cur.lastrowid,),
        )
        sid = cur.lastrowid
        for n in range(3):
            stamp = instant(T0).replace(tzinfo=None) + timedelta(seconds=n * 30)
            cur.executemany(
                """INSERT INTO seat_observation(session_id,sample_no,pos_id,frame_seq,capture_time,state,valid,publish_time)
                VALUES(%s,%s,%s,%s,%s,'AVAILABLE',1,%s)""",
                [(sid, n, p, n * 750, stamp, stamp) for p in LAYOUT.positions],
            )
            if n != 2:
                cur.execute(
                    """INSERT INTO monitoring_event(session_id,sample_no,event_type,occurred_at,trace_id,payload)
                VALUES(%s,%s,'STATE_PUBLISHED',%s,%s,%s)""",
                    (sid, n, stamp, str(uuid4()), json.dumps(FRAME)),
                )
        cur.executemany(
            "INSERT INTO seat_current_state(room_id,layout_version,pos_id,session_id,sample_no) VALUES('R',3,%s,%s,1)",
            [(p, sid) for p in LAYOUT.positions],
        )
    reader = FrameReader(db)
    frame, expired = reader.current("R", 3)
    assert not expired and len(frame["seats"]) == 137
    history = reader.history(
        "R", Window.parse({"from": T0, "to": "2026-01-01T00:02:00Z", "pageSize": "1", "page": "2"})
    )
    assert history["total"] == 2 and history["items"] == [frame]
    assert reader.history("R", Window.parse({"at": "2026-01-01T08:00:30+08:00"}))["items"] == [frame]
    assert reader.history("R", Window.parse({"from": T0, "to": "2026-01-01T00:00:30Z"}))["total"] == 1
