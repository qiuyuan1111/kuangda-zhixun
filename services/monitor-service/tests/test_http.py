import json
import logging
from unittest.mock import Mock
from uuid import uuid4

import httpx
import pytest

from monitor.api import PATH
from monitor.domain import Fault

pytestmark = pytest.mark.anyio


@pytest.fixture
async def client(api_for):
    store = Mock()
    store.replay.return_value = None
    store.create.return_value = {"taskId": "1", "status": "PENDING"}
    async with api_for(store) as api:
        api.store = store
        yield api


@pytest.mark.parametrize(
    ("code", "level", "wire_level"),
    [
        (0, logging.INFO, "INFO"),
        (40901, logging.WARNING, "WARN"),
        (50301, logging.ERROR, "ERROR"),
    ],
)
async def test_submit_log_level(client, headers, examples, caplog, code, level, wire_level):
    if code:
        client.store.create.side_effect = Fault(code)
    with caplog.at_level(logging.INFO, logger="monitor"):
        response = await client.post(PATH, json=examples["video"], headers=headers)

    assert response.json()["code"] == code
    (record,) = [item for item in caplog.records if item.name == "monitor"]
    assert record.levelno == level
    event = json.loads(record.getMessage())
    assert event["level"] == wire_level
    assert event["traceId"] == response.headers["X-Trace-Id"]
    assert event["code"] == code


@pytest.mark.parametrize(
    "patch",
    [
        {"mediaRef": "../a"},
        {"mediaRef": "https://example.invalid"},
        {"source": "LIVE"},
        {"slot": "S13"},
        {"slot": "S0"},
        {"date": "2026-02-29"},
        {"cameraId": None},
        {"source": "SIMULATED"},
        {"layoutVersion": True},
        {"layoutVersion": "3"},
        {"userId": "pretend"},
        {"inputKind": "PHOTO", "cameraId": None},
        {"inputKind": "SEQUENCE", "source": "REPLAY"},
        {"inputKind": "PHOTO"},
    ],
)
async def test_invalid_request(client, headers, examples, patch):
    response = await client.post(PATH, json=examples["video"] | patch, headers=headers)
    assert response.status_code == 400 and response.json()["code"] == 40001
    client.store.replay.assert_not_called()
    client.store.create.assert_not_called()


async def test_headers_and_draft(client, headers, examples):
    for change, code in [
        ({"X-Trace-Id": "bad"}, 40001),
        ({"Idempotency-Key": " "}, 40001),
        ({"Authorization": "Basic invalid"}, 40101),
        ({"Idempotency-Key": "a" * 129}, 40001),
    ]:
        response = await client.post(PATH, json=examples["video"], headers=headers | change)
        assert (
            response.json()["code"] == code
            and response.json()["traceId"] == response.headers["X-Trace-Id"]
        )
    assert (await client.post(PATH, json=examples["video"])).status_code == 401
    headers.pop("Idempotency-Key")
    assert (await client.post(PATH, json=examples["video"], headers=headers)).json()["code"] == 40001
    assert (await client.get(PATH + "/1")).status_code == 404
    client.store.create.assert_not_called()


async def test_no_object_access_on_replay(client, headers, examples):
    for patch in ({"mediaRef": "notMine"}, {"roomId": "another"}, {"cameraId": "another"}):
        r = await client.post(PATH, headers=headers, json=examples["video"] | patch)
        assert r.status_code == 403 and r.json()["code"] == 40301
    client.store.replay.assert_not_called()


async def test_a_rejection(client, headers, examples, upstream, layout):
    async def expect(code):
        response = await client.post(PATH, json=examples["video"], headers=headers)
        assert response.json()["code"] == code
        client.store.create.assert_not_called()

    layout["layoutVersion"] = 4
    await expect(40901)
    layout["layoutVersion"] = 3
    layout["seats"][0]["posId"] = "P2"
    await expect(50301)
    upstream["items"][0]["eligibility"] = "UNAVAILABLE"
    await expect(40302)
    upstream["items"][0]["reason"] = "SOURCE_UNAVAILABLE"
    await expect(50301)


async def test_unavailable_scope(client, headers, examples, upstream):
    scope = {"buildingId": "B3", "venueCategory": "普通教室", "date": "2026-12-16", "periodPair": "3-4"}
    upstream["unavailableScopes"] = [scope]
    assert (await client.post(PATH, json=examples["video"], headers=headers)).json()["code"] == 50301
    scope["periodPair"] = "5-6"
    assert (await client.post(PATH, json=examples["video"], headers=headers)).status_code == 200


async def test_outage(client, headers, examples, resources, monkeypatch):
    monkeypatch.setattr(resources.http, "get", Mock(side_effect=httpx.ReadTimeout("network")))
    assert (await client.post(PATH, json=examples["video"], headers=headers)).json()["code"] == 50301
    client.store.create.assert_not_called()


async def test_rate_limit(client, headers, examples, monkeypatch):
    monkeypatch.setattr("monitor.api.monotonic", lambda: 1.0)
    for _ in range(20):
        headers["Idempotency-Key"] = str(uuid4())
        assert (await client.post(PATH, json=examples["video"], headers=headers)).status_code == 200
    response = await client.post(PATH, json=examples["video"], headers=headers)
    assert response.status_code == 429 and response.json()["code"] == 42901
    assert response.headers["Retry-After"] == "1" and client.store.create.call_count == 20
    monkeypatch.setattr("monitor.api.monotonic", lambda: 2.0)
    assert (await client.post(PATH, json=examples["video"], headers=headers)).status_code == 200


async def test_eligibility_uses_same_snapshot_across_pages(
    client, headers, examples, resources, upstream, layout, monkeypatch
):
    def page_response(data):
        return httpx.Response(
            200, request=httpx.Request("GET", "https://a.invalid"), json={"code": 0, "data": data}
        )

    first = upstream | {"pageSize": 1, "total": 2, "items": [{"roomId": "other"}]}
    second = upstream | {"pageSize": 1, "total": 2, "page": 2}
    responses = [first, second, layout, first, second | {"snapshotVersion": "changed"}]
    get = Mock(side_effect=[page_response(d) for d in responses])
    monkeypatch.setattr(resources.http, "get", get)
    assert (await client.post(PATH, json=examples["video"], headers=headers)).status_code == 200
    assert get.call_args_list[1].kwargs["params"]["page"] == 2
    assert (await client.post(PATH, json=examples["video"], headers=headers)).json()["code"] == 50301
    assert client.store.create.call_count == 1
