"""Replay observations for the local B agent. Images never go into the index."""

import hashlib
import json
import time
from datetime import UTC, datetime
from pathlib import Path

from pydantic import BaseModel, Field

from ..domain import Sample, Seat, SeatSequence
from ..replay import Manifest, ReplayWorker
from ..streaming import STEP, mp4
from .regions import read_chart, regions

SAMPLES = 20


class Frame(BaseModel):
    number: int
    media_ms: int
    sequence: int
    observed_at: datetime
    inference_ms: float
    seats: dict[str, Seat]


class Channel(BaseModel):
    ref: str
    room: str
    version: int
    positions: dict[str, tuple[int, int]]
    regions: dict[str, str] = Field(default_factory=dict)
    frames: list[Frame] = Field(default_factory=list)
    failure: str = ""


class Survey(BaseModel):
    fingerprint: str
    model: str
    created: datetime
    channels: list[Channel]


def args(parser):
    for flag in ("assets", "mapping", "layouts", "cache"):
        parser.add_argument("--" + flag, required=True, type=Path)


class Evidence:
    """A TEST layout may reuse a physical camera. Never infer the layout from its name."""

    def __init__(self, assets: Path, mapping: Path, layouts: Path, cache: Path):
        self.worker = ReplayWorker(assets, threads=4, testing=True)
        self.cache = cache
        chart = cache.with_name("seat-map.csv")
        chart_bytes = chart.read_bytes() if chart.is_file() else b""
        self.chart = read_chart(chart_bytes)
        self.recovered = {}
        raw = mapping.read_bytes()
        self.plan = Manifest.model_validate_json(raw)
        self.layout = json.loads(layouts.read_text("utf-8-sig"))
        master = self.worker.manifest
        if (
            self.plan.hashes != master.hashes
            or self.plan.modelVersion != master.modelVersion
            or not self.plan.media
            or self.plan.media.keys() != master.media.keys()
            or len({b.room_id for b in self.plan.media.values()}) != len(self.plan.media)
        ):
            raise ValueError("授权素材与演示映射不一致")
        digest = hashlib.sha256(
            raw + layouts.read_bytes() + self.worker.file("bindings.json").read_bytes()
        )
        for name in ("domain.py", "vision.py", "appearance.py", "streaming.py", "replay.py"):
            digest.update((Path(__file__).parents[1] / name).read_bytes())
        digest.update(b"agent-index-v2-patch")
        digest.update(chart_bytes)
        self.fingerprint = digest.hexdigest()
        self.views = {}

    def _channel(self, ref):
        b = self.plan.media[ref]
        c = Channel(ref=ref, room=b.room_id, version=b.layout_version, positions={})
        original = self.worker.binding(ref)
        if (b.calibration, b.small) != (original.calibration, original.small):
            c.failure = "CALIBRATION_MISMATCH"
            return c
        seats = self.layout.get(b.room_id, {}).get("seats", [])
        loc = {s["posId"]: (s["row"], s["col"]) for s in seats}
        if (
            len(loc) != len(seats)
            or loc.keys() != b.positions.keys()
            or len(set(loc.values())) != len(loc)
        ):
            c.failure = "LAYOUT_MISMATCH"
            return c
        c.positions = loc
        return c

    def prepare(self, ref):
        if ref not in self.views:
            # Resolve and verify recording, camera-specific calibration and both models.
            path, view = self.worker.prepare(ref)
            self.plan.media[ref].validate_keys(view.keys)
            self.recovered[ref] = regions(
                self._channel(ref), self.worker.binding(ref), self.plan.media[ref], self.chart, view
            )
            self.views[ref] = path, view
        return self.views[ref]

    def _scan(self, channel):
        ref = channel.ref
        path, view = self.prepare(ref)
        channel.regions = self.recovered[ref]
        mapping = self.plan.media[ref]
        seq = SeatSequence(tuple(mapping.positions), False)
        for number, frame in enumerate(mp4(path, SAMPLES)):
            start = time.perf_counter()
            observed = datetime.now(UTC)
            if frame.media_ms // STEP != number:
                raise ValueError("回放采样周期错误")
            observations = view.observe(frame.image, self.worker._detector)
            detections = mapping.project(observations)
            detections.update({p: observations[k] for p, k in channel.regions.items()})
            states = seq.accept(Sample(number, frame.seq, observed, frame.media_ms, detections))
            if not states:
                raise ValueError("回放观测乱序")
            # A recovered crop alone may never introduce a newly available seat.
            for pos in channel.regions:
                if states[pos].state == "AVAILABLE":
                    states[pos] = Seat("UNKNOWN", False, "REGION_ONLY")
            channel.frames.append(
                Frame(
                    number=number,
                    media_ms=frame.media_ms,
                    sequence=frame.seq,
                    observed_at=observed,
                    inference_ms=round(1000 * (time.perf_counter() - start), 1),
                    seats=states,
                )
            )

    def collect(self, refresh=False):
        import cv2

        cv2.setNumThreads(1)
        channels = [self._channel(ref) for ref in sorted(self.plan.media)]
        if self.cache.is_file() and not refresh:
            try:
                old = Survey.model_validate_json(self.cache.read_bytes())
                if old.fingerprint == self.fingerprint and len(old.channels) == len(channels):
                    for prev, current in zip(old.channels, channels, strict=True):
                        if (
                            (prev.ref, prev.room, prev.version, prev.positions)
                            != (current.ref, current.room, current.version, current.positions)
                            or prev.failure
                            or current.failure
                            or len(prev.frames) != SAMPLES
                            or any(
                                f.seats.keys() != current.positions.keys()
                                or f.number != i
                                or f.media_ms // STEP != i
                                for i, f in enumerate(prev.frames)
                            )
                        ):
                            break
                    else:
                        # Cached observations are only relevant to these exact assets.
                        for asset in self.plan.hashes:
                            self.worker.checked(asset)
                        return old
            except (ValueError, OSError):
                pass
        for c in channels:
            if not c.failure:
                try:
                    self._scan(c)
                except (OSError, ValueError, RuntimeError, cv2.error) as exc:
                    c.failure = "INPUT_OR_INFERENCE_FAILED"
                    print(c.ref, type(exc).__name__, flush=True)
            print(c.ref, len(c.frames), "samples", c.failure, flush=True)
        survey = Survey(
            fingerprint=self.fingerprint,
            model=self.plan.modelVersion,
            created=datetime.now(UTC),
            channels=channels,
        )
        if not any(c.failure for c in channels):
            tmp = self.cache.with_suffix(".partial")
            tmp.write_text(survey.model_dump_json(), encoding="utf-8")
            tmp.replace(self.cache)
        return survey


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser()
    args(parser)
    Evidence(**vars(parser.parse_args())).collect(refresh=True)
