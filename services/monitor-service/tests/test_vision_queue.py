"""Exercise the single-process scheduler without systemd, video files or model dependencies."""

from concurrent.futures import Future, ThreadPoolExecutor
from contextlib import closing
from datetime import UTC, datetime, timedelta
from queue import Queue
from threading import Event
from types import SimpleNamespace
from unittest.mock import Mock

import pytest

from remote_server import serve
from remote_server.worker import ecs_vision as vision


def request(n=0):
    return {"op": "infer", "ref": "L01", "n": n}


class Worker:
    spec = SimpleNamespace(media={"L01": None})

    def __init__(self):
        self.calls = []
        self.started = Event()
        self.resume = Event()
        self.warms = Queue()

    def handle(self, q):
        if q["op"] == "health":
            return {"clips": 1}
        self.calls.append(q["n"])
        self.started.set()
        assert self.resume.wait(5)
        if q["n"] == 3:
            raise OSError("decode")
        return {
            **q,
            "seq": q["n"],
            "media": q["n"] * 30000,
            "captured": datetime.now(UTC).isoformat(),
            "preview": "a" * 64,
            "model": "cpu",
            "elapsed": 1,
            "rows": {},
            "jpeg": "never forward a frame",
        }

    def warm_next(self, ref, n):
        self.warms.put((ref, n))


@pytest.fixture
def submitted(monkeypatch):
    calls = Queue()

    class Tracked(Future):
        def result(self, timeout=None):
            calls.put(self)
            return super().result(timeout)

    monkeypatch.setattr(serve, "Future", Tracked)
    return lambda: calls.get(timeout=5)


def test_queue_merges_only_before_capture_and_keeps_health_available(submitted):
    worker = Worker()
    with closing(serve.Gateway(worker, capacity=2)) as gateway, ThreadPoolExecutor(4) as clients:
        first = clients.submit(gateway.query, request())
        in_progress = submitted()
        try:
            assert worker.started.wait(5)
            other = clients.submit(gateway.query, request(1))
            queued = submitted()
            again = clients.submit(gateway.query, request(1))
            assert submitted() is queued
            late = clients.submit(gateway.query, request())
            assert submitted() is not in_progress
            with pytest.raises(TimeoutError, match="queue full"):
                gateway.query(request(2))
            assert gateway.query({"op": "health"}) == {"clips": 1, "pictures": False}
        finally:
            worker.resume.set()
        assert "jpeg" not in first.result()
        assert again.result() == dict(other.result(), reused=True)
        assert "reused" not in late.result()
        assert worker.calls == [0, 1, 0]
        # Only the latest requested ordinal for this clip is eligible for idle work.
        assert worker.warms.get(timeout=5) == ("L01", 0)


def test_expired_queued_job_is_skipped_and_model_failure_does_not_stop_worker(submitted, monkeypatch):
    worker = Worker()
    clock = Mock(return_value=0)
    monkeypatch.setattr(serve, "time", SimpleNamespace(monotonic=clock))
    with closing(serve.Gateway(worker, lookahead=False)) as gateway, ThreadPoolExecutor(2) as clients:
        active = clients.submit(gateway.query, request())
        submitted()
        try:
            assert worker.started.wait(5)
            stale = clients.submit(gateway.query, request(1))
            submitted()
            clock.return_value = 26
        finally:
            worker.resume.set()
        assert active.result()["n"] == 0
        with pytest.raises(TimeoutError, match="expired"):
            stale.result()
        with pytest.raises(OSError):
            gateway.query(request(3))
        assert gateway.query(request(4))["n"] == 4
        assert worker.calls == [0, 3, 4]


def test_invalid_input_never_reaches_worker():
    worker = Worker()
    with closing(serve.Gateway(worker)) as gateway:
        for bad in (
            request(True),
            request(20),
            request(-1),
            dict(request(), ref="other"),
            dict(request(), ref=[]),
            dict(request(), path="bad"),
        ):
            with pytest.raises(ValueError):
                gateway.query(bad)
        assert not worker.calls


def test_prefetch_caches_only_metadata_and_requires_fresh_matching_decode(monkeypatch):
    worker = vision.ClipWorker.__new__(vision.ClipWorker)
    worker.spec = SimpleNamespace(media={"L01": None}, modelVersion="cpu")
    worker.asset = Mock(return_value="verified")
    worker.cache = vision.SampleCache()
    worker.observe = Mock(side_effect=lambda *_: {"preview": "a" * 64, "rows": {"P": [True]}})
    pixels = memoryview(b"1234")
    decode = Mock(return_value=(pixels, 30000, 750))
    monkeypatch.setattr(vision, "frame", decode)
    now = datetime(2026, 1, 1, tzinfo=UTC)
    monkeypatch.setattr(
        vision, "datetime", Mock(now=Mock(side_effect=[now + timedelta(seconds=n) for n in range(6)]))
    )
    worker.warm_next("L01", 7)
    worker.warm_next("L01", 19)
    decode.assert_not_called()
    worker.warm_next("L01", 0)
    worker.warm_next("L01", 0)
    assert decode.call_count == 1
    first = worker.handle(request(1))
    first["rows"]["P"].clear()
    second = worker.handle(request(1))
    assert first["reused"] and second["reused"] and second["rows"]["P"] == [True]
    assert second["captured"] > first["captured"]
    assert decode.call_count == 3 and worker.observe.call_count == 1
    for variant in ((pixels, 30001, 750), (pixels, 30001, 751), (memoryview(b"abcd"), 30001, 751)):
        decode.return_value = variant
        assert "reused" not in worker.handle(request(1))
    assert worker.observe.call_count == 4
    decode.side_effect = OSError("missing clip")
    with pytest.raises(OSError):
        worker.handle(request(1))


def test_cache_does_not_save_failures_or_oversized_results():
    cache = vision.SampleCache()
    args = ("L01", 0, 0, 0, memoryview(b"pixels"))
    with pytest.raises(OSError):
        cache.resolve(*args, Mock(side_effect=OSError()))
    assert not cache.has("L01", 0)
    cache.resolve(*args, lambda: {"rows": "x" * (20 * 1024)})
    assert not cache.has("L01", 0)
    with pytest.raises(ValueError):
        cache.resolve(*args, lambda: {"confidence": float("nan")})
    assert not cache.has("L01", 0)
