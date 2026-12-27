"""Compatibility adapter connecting the local demo driver to monitor.remote."""

from __future__ import annotations

import hashlib
import threading
import time

from monitor.remote import (
    DEFAULT_WORKER_VERSION,
    RemoteVision,
)
from monitor.remote import RemoteWorker as _BaseWorker
from settings import REMOTE, identity
from timeline import SharedRemote

version = DEFAULT_WORKER_VERSION


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class Vision:
    def __init__(self):
        self._remote: RemoteVision | None = None
        self.lock = threading.RLock()
        self.status = "connecting"
        self.last_ok = 0.0
        self.retry = 0.0
        self.seq = 0
        self.pictures: dict[tuple[str, int], str] = {}
        self.last_infer = ""
        self.handshake: dict | None = None
        self.provisioned = False
        self.last_error = ""
        self.live_waiting = threading.Event()

    @property
    def proc(self):
        return getattr(self._remote, "_proc", None) if self._remote else None

    @property
    def manifest(self):
        return self._connect().manifest

    @property
    def manifest_path(self):
        return self._connect().manifest_path

    def _connect(self) -> RemoteVision:
        if self._remote is None:
            self._remote = SharedRemote(
                bindings=REMOTE / "bindings.json",
                endpoint=REMOTE / "endpoint.json",
                host_key=REMOTE / "host.pub",
                identity=identity(),
            )
        return self._remote

    def close(self) -> None:
        with self.lock:
            remote, self._remote = self._remote, None
            if remote is not None:
                remote.close()
            self.status = "offline"

    def ask(self, op: str):
        if op != "health":
            raise ValueError("op")
        with self.lock:
            if time.monotonic() < self.retry:
                raise ConnectionError("识别服务重连等待中")
            try:
                result = self._connect().health()
                self.handshake = result
                self.status = "connected"
                self.last_ok = time.time()
                self.last_error = ""
                return result
            except Exception as exc:
                self.last_error = type(exc).__name__
                self.close()
                self.retry = time.monotonic() + 9
                raise

    def latest(self, after):
        with self.lock:
            try:
                health = self.ask("health")
                if health.get("timeline") != 1:
                    raise RuntimeError("云端尚未支持共享采样，请核对服务版本")
                result = self._connect().latest(after)
                if result:
                    _, batch = result
                    self.last_infer = max(x[1]["captured"] for x in batch.values())
                    self.seq += 1
                self.provisioned = True
                return result
            except Exception:
                self.close()
                raise

    def infer(self, ref: str, n: int):
        with self.lock:
            if time.monotonic() < self.retry:
                raise ConnectionError("识别服务离线")
            try:
                sample, raw = self._connect().archived(ref, n)
                self.status = "connected"
                self.last_ok = time.time()
                self.last_infer = raw["captured"]
                self.pictures[(ref, n)] = raw["preview"]
                self.seq += 1
                return sample, raw
            except Exception as exc:
                self.last_error = type(exc).__name__
                self.close()
                self.retry = time.monotonic() + 9
                raise


cloud = Vision()


class RemoteWorker(_BaseWorker):
    def __init__(self, stop=None, vision=None):
        self.stop = stop
        self.vision = vision if vision is not None else cloud
        super().__init__(self.vision, testing=True)

    def samples(self, ref, path, view, count):
        previous = None
        for n in range(count):
            while self.vision.live_waiting.is_set():
                if self.stop and self.stop.wait(0.15):
                    raise InterruptedError()
                if not self.stop:
                    time.sleep(0.15)
            if self.stop and self.stop.is_set():
                raise InterruptedError()
            sample, _ = self.vision.infer(ref, n)
            if previous and (
                sample.capture_time <= previous.capture_time
                or sample.frame_seq <= previous.frame_seq
                or sample.media_ms <= previous.media_ms
            ):
                raise ValueError("远端采样顺序无效")
            previous = sample
            yield sample
            time.sleep(0.055)
