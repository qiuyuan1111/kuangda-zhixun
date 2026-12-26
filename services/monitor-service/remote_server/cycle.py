"""One process owns the demo timeline. Readers never schedule a frame or advance the clock."""

from __future__ import annotations

import json
import logging
import threading
import time
from datetime import UTC, datetime
from uuid import uuid4

log = logging.getLogger("campus-ten")
INTERVAL = 30
POINTS = 20
MAX_AGE = 90


def wire(obj):
    data = json.dumps(obj, allow_nan=False, separators=(",", ":")).encode()
    if len(data) > 250_000:
        raise ValueError("snapshot exceeds relay limit")
    return data


class SharedCycle:
    """Build a whole generation outside the reader lock, then swap one immutable payload."""

    def __init__(self, gateway, *, clock=time.monotonic):
        self.gateway = gateway
        self.refs = tuple(sorted(gateway.worker.spec.media))
        if len(self.refs) != 10:
            raise ValueError("expected ten clips")
        self.clock = clock
        self.epoch = uuid4().hex
        self.stop = threading.Event()
        self.lock = threading.Lock()
        self.thread = threading.Thread(target=self.run, name="campus-cycle", daemon=True)
        self.latest = None
        self.previous = {}
        self.archive = {}
        self.ready = False
        self.counter = -1

    def start(self):
        self.thread.start()
        return self

    def run(self):
        deadline = self.clock()
        while not self.stop.is_set():
            start = self.clock()
            try:
                self.advance()
            except Exception:
                # Keep the last complete generation for at most MAX_AGE. Retry this index.
                log.exception("cycle_incomplete next=%d", self.counter + 1)
            deadline += INTERVAL
            if self.clock() > deadline:
                # Do not enqueue catch-up work after an overload or suspension.
                deadline = self.clock() + 1
            log.info("cycle=%d duration_ms=%d", self.counter, round(1000 * (self.clock() - start)))
            self.stop.wait(max(0, deadline - self.clock()))

    def advance(self):
        # This method has exactly one writer. Classification runs once for each publication,
        # using the same B rule as the read models. A failed batch cannot seed the next one.
        from monitor.domain import Observation, Sample, classify

        seq = self.counter + 1
        n = seq % POINTS
        rows = {}
        samples = {}
        for ref in self.refs:
            if self.stop.is_set():
                return
            item = self.gateway.query({"op": "infer", "ref": ref, "n": n})
            spec = self.gateway.worker.spec
            if (
                item["ref"] != ref
                or item["n"] != n
                or item["media"] // (1000 * INTERVAL) != n
                or item["model"] != spec.modelVersion
                or set(item["rows"]) != set(spec.media[ref].positions)
            ):
                raise ValueError("invalid local sample")
            sample = Sample(
                n,
                item["seq"],
                datetime.fromisoformat(item["captured"]),
                item["media"],
                {
                    pos: Observation(person, thing, reason)
                    for pos, (person, thing, _, reason) in item["rows"].items()
                },
            )
            last = self.previous.get(ref) if n else None
            if last and (last.capture_time >= sample.capture_time or last.frame_seq >= sample.frame_seq):
                raise ValueError("out-of-order capture")
            prior = (
                last.observations
                if last and (sample.capture_time - last.capture_time).total_seconds() <= MAX_AGE
                else {}
            )
            states = {}
            for pos, detection in sample.observations.items():
                seat = classify(detection, prior.get(pos), False)
                states[pos] = [seat.state, seat.valid, seat.reason]
            rows[ref] = {"sample": item, "seats": states}
            samples[ref] = sample
        oldest = min(s.capture_time for s in samples.values())
        newest = max(s.capture_time for s in samples.values())
        finished = datetime.now(UTC)
        if (finished - oldest).total_seconds() > MAX_AGE or newest > finished:
            raise ValueError("stale or future batch")
        key = f"{self.epoch}:{seq}"
        data = wire({"id": key, "n": n, "rooms": rows})
        archive = {(ref, n): wire(rows[ref]["sample"]) for ref in self.refs} if seq < POINTS else {}
        with self.lock:
            self.archive.update(archive)
            self.ready = len(self.archive) == POINTS * len(self.refs)
            self.latest = (key, oldest, data)
            self.previous = samples
            self.counter = seq

    def query(self, q):
        if type(q) is not dict:
            raise ValueError()
        if q == {"op": "health"}:
            return dict(self.gateway.query(q), timeline=1, archive_ready=self.ready)
        if q.get("op") == "infer" and q.get("mode") == "latest":
            if set(q) != {"op", "mode", "after"} or type(q["after"]) is not str or len(q["after"]) > 64:
                raise ValueError()
            with self.lock:
                latest = self.latest
            if latest is None:
                return {"pending": True}
            key, oldest, data = latest
            if (datetime.now(UTC) - oldest).total_seconds() > MAX_AGE:
                raise TimeoutError("snapshot expired")
            if q["after"] == key:
                return {"unchanged": key}
            return json.loads(data)
        if q.get("op") == "infer" and q.get("mode") == "archive":
            ref, n = q.get("ref"), q.get("n")
            if set(q) != {"op", "mode", "ref", "n"} or type(ref) is not str or type(n) is not int:
                raise ValueError()
            with self.lock:
                if not self.ready:
                    raise ValueError("archive not ready")
                data = self.archive[(ref, n)]
            return dict(json.loads(data), reused=True)
        # Legacy v1 clients request individual points. They share the very same serialized
        # detector and verified per-pixel cache. They cannot move the timeline.
        return self.gateway.query(q)

    def close(self):
        self.stop.set()
        if self.thread.is_alive():
            self.thread.join()
        self.gateway.close()
