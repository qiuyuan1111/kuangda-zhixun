"""同键只读请求可共用一次 I/O，不共用鉴权、时间判定、trace 和响应。"""

import asyncio
from concurrent.futures import Future, ThreadPoolExecutor
from datetime import UTC, datetime, timedelta
from threading import Event
from unittest.mock import Mock
from uuid import uuid4

import httpx
import pytest
from fastapi import FastAPI

from monitor import singleflight
from monitor.domain import Fault
from monitor.infrastructure.resource import ResourceClient
from monitor.readback import Layout, read_router

NOW = datetime(2026, 1, 1, tzinfo=UTC)


@pytest.fixture
def waiting(monkeypatch):
    """Signal when a follower has joined, independent of thread scheduling."""
    joined = Event()

    class Tracked(Future):
        def result(self, timeout=None):
            joined.set()
            return super().result(timeout)

    monkeypatch.setattr(singleflight, "Future", Tracked)
    return joined


def test_capacity_timeout_failure_and_recovery(waiting):
    group = singleflight.SingleFlight(capacity=1)
    entered, release = Event(), Event()

    def fail():
        entered.set()
        assert release.wait(5)
        raise Fault(40302)

    with ThreadPoolExecutor(max_workers=2) as pool:
        first = pool.submit(group.read, "room", fail)
        assert entered.wait(5)
        try:
            for key, limit in (("other", 1), ("room", 0.01), ("room", 0)):
                with pytest.raises(Fault, match="50301"):
                    group.read(key, lambda: pytest.fail("unexpected read"), timeout=limit)
            waiting.clear()
            other = pool.submit(group.read, "room", fail)
            assert waiting.wait(5)
        finally:
            release.set()
        for pending in (first, other):
            with pytest.raises(Fault, match="40302"):
                pending.result()
    assert group.read("room", lambda: 1) == 1
    assert group.read("room", lambda: 2) == 2


def test_eligibility_is_checked_for_each_instant_and_slot(waiting):
    entered, release = Event(), Event()
    client = ResourceClient(Mock())

    def eligibility(path, trace, deadline, *, date, slot):
        if slot == "S1":
            entered.set()
            assert release.wait(5)
        return dict(
            roomId="R",
            date=date,
            slot=slot,
            reason=None,
            eligibility="AVAILABLE",
            validFrom=NOW.isoformat(),
            validTo=(NOW + timedelta(seconds=2)).isoformat(),
        )

    client._get = Mock(side_effect=eligibility)
    client._layout = Mock(return_value=Layout(3, ("P",)))
    with ThreadPoolExecutor(max_workers=2) as pool:
        first = pool.submit(client.current_layout, "R", "a", NOW, "S1")
        assert entered.wait(5)
        try:
            second = pool.submit(client.current_layout, "R", "b", NOW + timedelta(seconds=2), "S1")
            assert waiting.wait(5)
            assert client.current_layout("R", "c", NOW, "S2").version == 3
        finally:
            release.set()
        assert first.result().version == 3
        with pytest.raises(Fault, match="40302"):
            second.result()
    assert client._get.call_count == 2
    assert client._layout.call_count == 2
    client._get.side_effect = Fault(50301)
    with pytest.raises(Fault, match="50301"):
        client.current_layout("R", "d", NOW, "S1")


@pytest.mark.parametrize("history", [False, True])
def test_concurrent_reads_keep_access_freshness_and_trace_separate(waiting, history):
    reader = Mock()
    entered, release = Event(), Event()
    frame = dict(
        layoutVersion=3,
        captureTime=NOW.isoformat(),
        source="SIMULATED",
        seats=[dict(posId="P", valid=True, state="AVAILABLE")],
    )

    def fetch(room, query):
        if room == "R" and (query.page == 1 if history else query == 3):
            entered.set()
            assert release.wait(5)
        if history:
            return dict(items=[frame], page=query.page, pageSize=query.size, total=1)
        return dict(frame, layoutVersion=query), False

    target = reader.history if history else reader.current
    target.side_effect = fetch
    authorize = Mock(side_effect=lambda token, *_: "SERVICE_D" if token == "ok" else "unknown")
    other = str(uuid4())
    active = Mock(side_effect=lambda room, trace: Layout(4 if trace == other else 3, ("P",)))
    clock = Mock(side_effect=[NOW, NOW + timedelta(seconds=90), NOW + timedelta(seconds=91)])
    app = FastAPI()
    app.include_router(read_router(reader, authorize, active, clock=clock))
    path = "history?at=2026-01-01T00:00:00Z" if history else "latest"

    async def run():
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app),
            base_url="http://b/api/v1/monitor/rooms/R/states/",
        ) as client:

            async def get(trace, token="ok", url=path):
                response = await client.get(
                    url, headers={"Authorization": "Bearer " + token, "X-Trace-Id": trace}
                )
                assert response.headers["X-Trace-Id"] == response.json()["traceId"] == trace
                return response.json()

            a = asyncio.create_task(get(str(uuid4())))
            assert await asyncio.to_thread(entered.wait, 5)
            try:
                b = asyncio.create_task(get(str(uuid4())))
                assert await asyncio.to_thread(waiting.wait, 5)
                assert (await get(str(uuid4()), token="denied"))["code"] == 40301
                distinct = await get(other, url=path + "&page=2" if history else path)
                assert distinct["data"]["page" if history else "layoutVersion"] == (2 if history else 4)
            finally:
                release.set()
            results = await asyncio.gather(a, b)
            assert target.call_count == 2 and authorize.call_count == 4
            assert [r["code"] for r in results] == [0, 0]
            if history:
                assert results[0]["data"] == results[1]["data"]
                active.assert_not_called()
            else:
                assert sorted(r["data"]["seats"][0]["state"] for r in results) == [
                    "AVAILABLE",
                    "UNKNOWN",
                ]
                assert active.call_count == 3
            target.side_effect = Fault(50301)
            assert (await get(str(uuid4())))["code"] == 50301

    asyncio.run(run())
