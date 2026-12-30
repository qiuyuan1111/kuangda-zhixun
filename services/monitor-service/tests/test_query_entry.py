"""通过部署入口检查路由、服务身份、A 资格和数据库读回。"""

import json
import os
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from unittest.mock import Mock
from uuid import uuid4

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa

from monitor import main
from monitor.domain import Observation, Sample, SeatSequence
from monitor.provenance import save_observations
from monitor.publishing import record_frame

ROOT = "/api/v1/monitor/rooms/B3-B101/states"
AT = "2026-12-16T02:01:00Z"
NOW = datetime(2026, 12, 16, 2, 30, tzinfo=UTC)
pytestmark = pytest.mark.anyio


@pytest.fixture
def config(monkeypatch, tmp_path):
    for key, value in {
        "JWKS_URL": "https://auth.invalid/jwks",
        "ISSUER": "issuer",
        "AUDIENCE": "monitor",
        "CATALOG": str(tmp_path / "assets"),
        "DB_HOST": "db.invalid",
        "DB_USER": "offline",
        "DB_PASSWORD": str(uuid4()),
        "IDEMPOTENCY_HOURS": "24",
        "RESOURCE_URL": "https://a.invalid",
        "SERVICE_TOKEN": str(uuid4()),
        "ENV": "test",
    }.items():
        monkeypatch.setenv("B_" + key, value)
    monkeypatch.delenv("B_QUERY_POLICY", raising=False)


async def test_deployed_routes(config, contract):
    app = main.build()
    async with (
        app.router.lifespan_context(app),
        httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://b") as client,
    ):
        for path, operations in contract["paths"].items():
            for method in ("get", "post"):
                if method in operations:
                    response = await client.request(method, path.replace("{roomId}", "B3-B101"))
                    assert response.status_code == 401, (path, response.text)
                    assert response.json()["code"] == 40101
                    assert response.headers["X-Trace-Id"] == response.json()["traceId"]


@pytest.fixture(scope="module")
def key():
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


@pytest.fixture
def live(config, tmp_path, monkeypatch, layout, key):
    policy = tmp_path / "query.json"
    history = dict(
        roomId="B3-B101", scope="case.view", start="2026-12-16T02:00:00Z", end="2026-12-16T03:00:00Z"
    )
    clients = {
        "c": dict(principal="SERVICE_C", latest={"B3-B101": "read"}),
        "d": dict(principal="SERVICE_D", latest={"B3-B101": "read"}, history=[history]),
        "e": dict(principal="SERVICE_E", history=[history | dict(ticketId="case")]),
    }
    policy.write_text(json.dumps(dict(clients=clients, slots={"S3": ["10:10", "11:00"]})))
    monkeypatch.setenv("B_QUERY_POLICY", str(policy))
    keys = Mock()
    keys.get_signing_key.return_value = SimpleNamespace(key=key.public_key())
    monkeypatch.setattr(main, "PyJWKClient", lambda *a, **kw: keys)
    monkeypatch.setattr(main, "datetime", SimpleNamespace(now=NOW.astimezone))

    def headers(client="d", **claims):
        now = int(datetime.now(UTC).timestamp())
        values = dict(
            iss="issuer",
            aud="monitor",
            clientId=client,
            sub=client,
            iat=now,
            exp=now + 300,
            nbf=now,
            jti=str(uuid4()),
            tokenType="SERVICE",
            scope="read case.view",
        )
        token = jwt.encode(values | claims, key, algorithm="RS256", headers={"kid": "local"})
        return {"Authorization": "Bearer " + token, "X-Trace-Id": str(uuid4())}

    eligibility = dict(
        roomId="B3-B101",
        date="2026-12-16",
        slot="S3",
        eligibility="AVAILABLE",
        reason=None,
        validFrom="2026-12-16T10:10:00+08:00",
        validTo="2026-12-16T12:00:00+08:00",
    )
    calls = []

    def upstream(req):
        calls.append(req)
        if req.url.path.endswith("/eligibility"):
            assert dict(req.url.params) == {"date": "2026-12-16", "slot": "S3"}
            data = eligibility
        else:
            assert req.url.path.endswith("/layout")
            data = layout
        return httpx.Response(200, json=dict(code=0, data=data, traceId=req.headers["X-Trace-Id"]))

    def resource(**kwargs):
        return httpx.Client(transport=httpx.MockTransport(upstream), **kwargs)

    monkeypatch.setattr(main, "httpx", SimpleNamespace(Client=resource))
    return SimpleNamespace(
        headers=headers, policy=policy, eligibility=eligibility, calls=calls, layout=layout
    )


@pytest.fixture
async def api(live, monkeypatch):
    reader = Mock()
    reader.current.return_value = (None, False)
    reader.history.return_value = dict(items=[], page=1, pageSize=20, total=0)
    monkeypatch.setattr(main, "FrameReader", lambda db: reader)
    app = main.build()
    async with (
        app.router.lifespan_context(app),
        httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://b") as http,
    ):
        yield http, reader


@pytest.mark.parametrize(
    ("start", "end"),
    [
        ("2026-12-16T10:10:00+08:00", "2026-12-16T12:00:00+08:00"),
        ("2026-12-16T00:00+08:00", "2026-12-17T00:00+08:00"),
        ("2026-12-16T10:30+08:00", "2026-12-16T02:30:00.001Z"),
        ("2026-12-16T02:30Z", "2026-12-16T02:31Z"),
    ],
)
async def test_current_scope_trace_and_layout(api, live, start, end):
    http, reader = api
    live.eligibility.update(validFrom=start, validTo=end)
    req = live.headers("c")
    res = await http.get(ROOT + "/latest", headers=req)
    assert res.status_code == 404 and res.json()["code"] == 40401
    reader.current.assert_called_once_with("B3-B101", 3)
    assert [r.url.path for r in live.calls] == [
        "/api/v1/resource/rooms/B3-B101/eligibility",
        "/api/v1/resource/rooms/B3-B101/layout",
    ]
    for r in live.calls:
        assert r.headers["X-Trace-Id"] == res.json()["traceId"] == req["X-Trace-Id"]
        assert r.headers["Authorization"] != req["Authorization"]


@pytest.mark.parametrize(
    ("fields", "expected"),
    [
        ({"eligibility": "UNAVAILABLE", "reason": "CLOSED"}, 40302),
        ({"eligibility": "UNAVAILABLE", "reason": "SOURCE_UNAVAILABLE"}, 50301),
        ({"roomId": "other"}, 50301),
        ({"validTo": NOW.isoformat()}, 40302),
        ({"validTo": "2026-12-16T10:30+08:00"}, 40302),
        ({"validFrom": "2026-12-16T10:31+08:00"}, 40302),
        ({"validFrom": None}, 50301),
        ({"validFrom": "2026-12-16T10:10"}, 50301),
        ({"validTo": "2026-12-16T12:00+08:60"}, 50301),
        ({"validFrom": "2026-12-16T09:60+08:00"}, 50301),
        ({"validFrom": "2026-02-30T10:10+08:00"}, 50301),
        ({"validFrom": "2026-12-16T10:10.123+08:00"}, 50301),
    ],
)
async def test_unavailable_or_unverifiable(api, live, fields, expected):
    http, reader = api
    live.eligibility.update(fields)
    res = await http.get(ROOT + "/latest", headers=live.headers())
    assert res.json()["code"] == expected and res.json()["data"] is None
    assert len(live.calls) == 1
    reader.current.assert_not_called()


async def test_minute_precision_is_not_a_history_query_format(api, live):
    http, reader = api
    res = await http.get(ROOT + "/history", params={"at": "2026-12-16T02:01Z"}, headers=live.headers())
    assert res.status_code == 400 and res.json()["code"] == 40001
    assert not live.calls and not reader.method_calls


async def test_denied_requests_do_not_reach_dependencies(api, live):
    http, reader = api
    for client, claims, endpoint, code in [
        ("c", {}, "/history?at=" + AT, 40301),
        ("e", {}, "/latest", 40301),
        ("c", {"aud": "other"}, "/latest", 40101),
        ("c", {"exp": 0}, "/latest", 40101),
        ("d", {"tokenType": "USER"}, "/latest", 40301),
        ("d", {"scope": "case.view"}, "/latest", 40301),
        ("e", {"scope": "read"}, "/history?at=" + AT, 40301),
        ("d", {}, "/history?from=" + AT + "&to=2026-12-16T03:00:01Z", 40301),
        ("d", {}, "/history?at=2026-12-16T03:00:00Z", 40301),
    ]:
        res = await http.get(ROOT + endpoint, headers=live.headers(client, **claims))
        assert res.json()["code"] == code and res.json()["data"] is None
    res = await http.get(ROOT.replace("B101", "B102") + "/latest", headers=live.headers())
    assert res.json()["code"] == 40301
    assert not live.calls and not reader.method_calls


async def test_history_authorization_reload(api, live):
    http, reader = api
    for service in ("d", "e"):
        res = await http.get(ROOT + "/history", params={"at": AT}, headers=live.headers(service))
        assert res.status_code == 200 and res.json()["data"]["total"] == 0
    config = json.loads(live.policy.read_text())
    del config["clients"]["e"]["history"][0]["ticketId"]
    live.policy.write_text(json.dumps(config))
    res = await http.get(ROOT + "/history", params={"at": AT}, headers=live.headers("e"))
    assert res.json()["code"] == 40301
    live.policy.unlink()
    res = await http.get(ROOT + "/latest", headers=live.headers("d"))
    assert res.json()["code"] == 50301
    assert reader.history.call_count == 2 and not live.calls


async def test_mysql_entry_reads_same_published_frame(live, monkeypatch):
    name = os.getenv("B_TEST_DATABASE", "")
    if not name:
        pytest.skip("需要独立 MySQL 验证库")
    assert name.startswith("campus_monitor_test_")
    db = main.MySQL(
        dict(
            host="127.0.0.1",
            database=name,
            user="monitor_test",
            password=os.environ["B_TEST_PASSWORD"],
            port=int(os.environ["B_TEST_PORT"]),
        ),
        24,
    )
    monkeypatch.setattr(main, "MySQL", lambda *_: db)
    with db.transaction() as cur:
        cur.execute("INSERT INTO camera(camera_id,room_id) VALUES('B02-CAM','B3-B101')")
        sessions = {}
        for source, kind in [("SIMULATED", "SEQUENCE"), ("REPLAY", "VIDEO")]:
            cur.execute(
                """INSERT INTO monitoring_task
                   (room_id,layout_version,study_date,slot,source,input_kind,media_ref,status)
                   VALUES('B3-B101',3,'2026-12-16','S3',%s,%s,'query-test','RUNNING')""",
                (source, kind),
            )
            cur.execute(
                "INSERT INTO monitoring_session(task_id,camera_id,model_version) VALUES(%s,'B02-CAM','q1')",
                (cur.lastrowid,),
            )
            sessions[source] = cur.lastrowid
    positions = tuple(seat["posId"] for seat in live.layout["seats"])
    observations = dict.fromkeys(positions, Observation(False, False))
    # MySQL DATETIME(3) 默认四舍五入，事件按毫秒截断。这里同时覆盖进位和普通小数。
    captured = (NOW - timedelta(seconds=15)).replace(microsecond=999998)
    published = (NOW - timedelta(seconds=1)).replace(microsecond=123800)
    sample = Sample(0, 0, captured, 0, observations)
    seats = SeatSequence(positions, False).accept(sample)
    event = record_frame(db, sessions["SIMULATED"], sample, seats, positions, clock=lambda: published)
    assert event["occurredAt"] == event["payload"]["publishTime"] == "2026-12-16T02:29:59.123Z"
    assert event["payload"]["captureTime"] == "2026-12-16T02:29:45.999Z"
    # 采集时刻在数据库和对外协议里相同，不能因为多出几微秒而推进当前帧。
    same_ms = replace(sample, number=1, frame_seq=1, capture_time=captured + timedelta(microseconds=1))
    assert record_frame(db, sessions["SIMULATED"], same_ms, seats, positions) is None
    replay = Sample(0, 0, NOW, 0, observations)
    with db.transaction() as cur:
        cur.execute(
            """SELECT o.capture_time,o.publish_time,o.confirmed_at,e.occurred_at
               FROM seat_observation o JOIN monitoring_event e USING(session_id,sample_no)
               WHERE o.session_id=%s""",
            (sessions["SIMULATED"],),
        )
        rows = cur.fetchall()
        assert len(rows) == len(positions)
        for row in rows:
            assert row["capture_time"] == captured.replace(tzinfo=None, microsecond=999000)
            assert row["publish_time"] == published.replace(tzinfo=None, microsecond=123000)
            assert row["confirmed_at"] == row["occurred_at"] == row["publish_time"]
        save_observations(cur, sessions["REPLAY"], replay, seats, NOW)
    app = main.build()
    async with (
        app.router.lifespan_context(app),
        httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://b") as http,
    ):
        live.eligibility.update(validFrom="2026-12-16T10:10+08:00", validTo="2026-12-16T11:00+08:00")
        current = await http.get(ROOT + "/latest", headers=live.headers("c"))
        assert current.status_code == 200
        frame = current.json()["data"]
        assert frame["source"] == "SIMULATED"
        assert len(frame["seats"]) == 4 and all(s["valid"] for s in frame["seats"])
        assert frame == event["payload"]
        result = await http.get(
            ROOT + "/history", headers=live.headers("e"), params={"at": frame["captureTime"]}
        )
        assert result.status_code == 200 and result.json()["data"]["items"] == [frame]
        history = await http.get(
            ROOT + "/history", headers=live.headers("d"), params={"at": NOW.isoformat()}
        )
        assert history.status_code == 200
        (replay_frame,) = history.json()["data"]["items"]
        assert replay_frame["source"] == "REPLAY"
        assert replay_frame["sessionId"] == str(sessions["REPLAY"])
        assert (await http.get(ROOT + "/latest", headers=live.headers("d"))).json()["data"] == frame
        live.layout["layoutVersion"] += 1
        assert (await http.get(ROOT + "/latest", headers=live.headers())).json()["code"] == 40401


async def test_read_audit_without_sensitive_values(api, live, caplog):
    http, reader = api
    headers = live.headers()
    del headers["X-Trace-Id"]
    res = await http.get(ROOT + "/latest", headers=headers)
    trace = res.headers["X-Trace-Id"]
    assert res.json()["traceId"] == trace == live.calls[0].headers["X-Trace-Id"]
    records = [r.getMessage() for r in caplog.records if r.name == "monitor"]
    assert (
        len(records) == 1 and headers["Authorization"] not in records[0] and "B3-B101" not in records[0]
    )
    event = json.loads(records[0])
    assert event["traceId"] == trace and event["route"] == "/api/v1/monitor/rooms/{roomId}/states/latest"
    assert event["event"] == "monitor.state.latest" and event["code"] == 40401
    bad = await http.get(ROOT + "/latest", headers=headers | {"X-Trace-Id": "bad"})
    assert bad.json()["code"] == 40001 and reader.current.call_count == 1


@pytest.mark.parametrize(
    ("slots", "code"),
    [
        ({"S3": ["09:00", "10:30"]}, 40302),
        ({"S3": ["10:10", "11:00"], "S4": ["10:15", "11:00"]}, 50301),
        ({}, 50301),
    ],
)
async def test_slot_missing_ambiguous_or_closed(api, live, slots, code):
    http, reader = api
    policy = json.loads(live.policy.read_text())
    live.policy.write_text(json.dumps(policy | {"slots": slots}))
    res = await http.get(ROOT + "/latest", headers=live.headers())
    assert res.json()["code"] == code and not live.calls and not reader.method_calls


HEALTH = "/api/v1/monitor/health/rooms"


async def test_health_is_a_separate_service_grant(api, live, monkeypatch):
    from unittest.mock import MagicMock

    http, reader = api
    tx = MagicMock()
    cursor = tx.return_value.__enter__.return_value
    cursor.fetchall.return_value = []
    monkeypatch.setattr(main.ReadPool, "transaction", tx)
    assert (await http.get(HEALTH)).status_code == 401
    assert (await http.get(HEALTH, headers={"Authorization": "Bearer bad"})).status_code == 401
    headers = live.headers("e", scope="health.read")
    assert (await http.get(HEALTH, headers=headers)).status_code == 403
    policy = json.loads(live.policy.read_text())
    for grant in policy["clients"].values():
        grant["health"] = {"B3-B101": "health.read", "other": "other.scope"}
    live.policy.write_text(json.dumps(policy))
    for identity in ("c", "d"):
        assert (await http.get(HEALTH, headers=live.headers(identity, scope="health.read"))).status_code == 403
    assert (await http.get(HEALTH, headers=live.headers("e"))).status_code == 403
    assert (await http.get(HEALTH + "?roomId=other", headers=headers)).status_code == 403
    assert (await http.get(ROOT + "/latest", headers=headers)).status_code == 403
    for query in ("?roomId=", "?roomId=a&roomId=b", "?extra=1"):
        assert (await http.get(HEALTH + query, headers=headers)).status_code == 400
    tx.assert_not_called()
    for query in ("", "?roomId=B3-B101"):
        response = await http.get(HEALTH + query, headers=headers)
        assert response.status_code == 200
        assert response.json()["data"] == []
        assert response.json()["traceId"] == headers["X-Trace-Id"]
        assert cursor.execute.call_args.args[1] == (("B3-B101",),)
    assert cursor.execute.call_count == 2
    assert not live.calls
    reader.current.assert_not_called()
