"""Read-only live and archive requests on a shared server clock. No private assets."""

from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace

import pytest

from remote_server.cycle import SharedCycle
from remote_server.relay import allowed


class Decoder:
    def __init__(self):
        media = {f"L{i:02}": SimpleNamespace(positions={"P1": "a", "P2": "b"}) for i in range(1, 9)}
        media.update(S01=media["L01"], S02=media["L01"])
        self.worker = SimpleNamespace(spec=SimpleNamespace(media=media, modelVersion="test"))
        self.decoded = []
        self.fail = None
        self.t = datetime.now(UTC) - timedelta(seconds=30)

    def query(self, q):
        if q["op"] == "health":
            return {"pictures": False}
        ref, n = q["ref"], q["n"]
        if self.fail == ref:
            raise RuntimeError("media unavailable")
        self.decoded.append((ref, n))
        self.t += timedelta(milliseconds=1)
        return dict(
            ref=ref,
            n=n,
            media=30_000 * n,
            seq=300 * n,
            model="test",
            preview="a" * 64,
            captured=self.t.isoformat(),
            elapsed=10,
            rows={"P1": [True, False, 0.9, None], "P2": [None, None, None, "UNMAPPED"]},
        )


def latest(cycle, after=""):
    return cycle.query({"op": "infer", "mode": "latest", "after": after})


def test_late_join_and_concurrent_readers_cannot_trigger_or_change_inference():
    d = Decoder()
    c = SharedCycle(d)
    assert latest(c) == {"pending": True}
    c.advance()
    first = latest(c)
    assert first["rooms"]["S01"]["seats"]["P1"][0] == "UNKNOWN"
    c.advance()
    with ThreadPoolExecutor(max_workers=12) as pool:
        out = list(pool.map(lambda _: latest(c), range(60)))
    assert len(d.decoded) == 20
    assert all(x == out[0] for x in out)
    assert out[0]["rooms"]["S01"]["seats"]["P1"][0] == "OCCUPIED"
    assert latest(c, first["id"]) == out[0]
    assert latest(c, out[0]["id"]) == {"unchanged": out[0]["id"]}
    out[0]["rooms"].clear()
    assert len(latest(c)["rooms"]) == 10


def test_failed_round_never_replaces_partial_or_advances_clock():
    d = Decoder()
    c = SharedCycle(d)
    c.advance()
    good = latest(c)
    d.fail = "L07"
    with pytest.raises(RuntimeError):
        c.advance()
    assert latest(c) == good
    d.fail = None
    c.advance()
    assert latest(c)["n"] == 1
    key, _, data = c.latest
    c.latest = (key, datetime.now(UTC) - timedelta(seconds=91), data)
    with pytest.raises(TimeoutError):
        latest(c, key)


def test_one_archive_is_shared_across_clients_and_loops():
    d = Decoder()
    c = SharedCycle(d)
    q = {"op": "infer", "mode": "archive", "ref": "S01", "n": 0}
    with pytest.raises(ValueError):
        c.query(q)
    for i in range(20):
        c.advance()
        assert latest(c)["n"] == i
    assert c.query({"op": "health"})["archive_ready"]
    a = c.query(q)
    assert len(d.decoded) == 200 and len(set(d.decoded)) == 200
    assert a == c.query(q) and len(d.decoded) == 200
    c.advance()
    again = latest(c)
    assert again["n"] == 0 and again["id"].endswith(":20")
    assert again["rooms"]["S01"]["seats"]["P1"][0] == "UNKNOWN"
    assert c.query(q) == a and len(c.archive) == 200
    assert a["captured"] != again["rooms"]["S01"]["sample"]["captured"]


def test_relay_is_limited_to_exact_request_shapes():
    point = dict(op="infer", ref="S01", n=0)
    assert allowed({"op": "health"})
    assert allowed(point)
    assert allowed(dict(point, mode="archive"))
    assert allowed(dict(op="infer", mode="latest", after="a" * 32 + ":20"))
    for invalid in (
        [],
        {"op": "picture"},
        dict(point, n=False),
        dict(point, n=20),
        dict(point, mode="unknown"),
        dict(point, mode="archive", file="bad"),
        dict(point, mode="latest"),
        dict(op="infer", mode="latest", after="../bad"),
        dict(op="health", n=0),
    ):
        assert not allowed(invalid)
