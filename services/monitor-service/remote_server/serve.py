"""One Linux worker shared across restricted SSH connections. Never export video or JPEG."""

import json
import logging
import os
import socket
import socketserver
import sys
import threading
import time
from collections import OrderedDict
from concurrent.futures import Future
from pathlib import Path

release = "vision-565bcfc61806abea"
limit = threading.BoundedSemaphore(24)
log = logging.getLogger("campus-ten")


class Gateway:
    """Bound the queue before submission. Only requests preceding the decode can share it."""

    def __init__(self, worker, *, capacity=10, timeout=25, lookahead=True):
        self.worker = worker
        self.capacity = capacity
        self.timeout = timeout
        self.lookahead = lookahead
        self.ready = threading.Condition()
        self.waiting = OrderedDict()
        self.ahead = OrderedDict()
        self.stopping = False
        self.thread = threading.Thread(target=self._serve, name="vision", daemon=True)
        self.thread.start()

    def _serve(self):
        idle_after = 0
        while True:
            with self.ready:
                self.ready.wait_for(lambda: self.waiting or self.ahead or self.stopping)
                if self.stopping:
                    return
                if self.waiting:
                    key, (entered, job) = self.waiting.popitem(last=False)
                else:
                    # Give a serial client time to submit the next room. Wake immediately on demand.
                    delay = idle_after - time.monotonic()
                    if delay > 0:
                        self.ready.wait(delay)
                        continue
                    key = self.ahead.popitem(last=False)
                    job = None
            if job is None:
                try:
                    self.worker.warm_next(*key)
                except Exception:
                    log.warning("lookahead_failed")
                continue
            try:
                result = self._run(key, entered)
            except Exception as exc:
                log.warning(
                    "inference_failed duration_ms=%d", round(1000 * (time.monotonic() - entered))
                )
                job.set_exception(exc)
            else:
                if self.lookahead:
                    with self.ready:
                        self.ahead[key[0]] = key[1]
                job.set_result(result)
            idle_after = time.monotonic() + 0.35

    def _run(self, key, entered):
        started = time.monotonic()
        if started - entered >= self.timeout:
            raise TimeoutError("expired before decode")
        ref, n = key
        data = self.worker.handle({"op": "infer", "ref": ref, "n": n})
        result = {
            field: data[field]
            for field in ["ref", "n", "seq", "media", "captured", "preview", "model", "elapsed", "rows"]
        }
        if data.get("reused") is True:
            result["reused"] = True
        log.info(
            "queue_ms=%d compute_ms=%d cache_hit=%d",
            round(1000 * (started - entered)),
            result["elapsed"],
            int("reused" in result),
        )
        return result

    def query(self, q):
        if type(q) is not dict or set(q) - {"op", "ref", "n"}:
            raise ValueError()
        if q.get("op") == "health":
            return dict(self.worker.handle({"op": "health"}), pictures=False)
        ref, n = q.get("ref"), q.get("n")
        if (
            q.get("op") != "infer"
            or type(ref) is not str
            or ref not in self.worker.spec.media
            or type(n) is not int
            or not 0 <= n < 20
        ):
            raise ValueError()
        entered = time.monotonic()
        key = ref, n
        with self.ready:
            if self.stopping:
                raise RuntimeError("gateway closed")
            joined = key in self.waiting
            if joined:
                _, job = self.waiting[key]
            else:
                if len(self.waiting) >= self.capacity:
                    log.warning("queue_full")
                    raise TimeoutError("queue full")
                job = Future()
                self.waiting[key] = entered, job
                self.ready.notify()
        try:
            result = job.result(timeout=self.timeout)
        except TimeoutError:
            log.warning("inference_timeout duration_ms=%d", round(1000 * (time.monotonic() - entered)))
            raise
        return dict(result, reused=True) if joined else result

    def close(self):
        with self.ready:
            self.stopping = True
            for _, job in self.waiting.values():
                job.cancel()
            self.waiting.clear()
            self.ahead.clear()
            self.ready.notify()
        self.thread.join()


class Peer(socketserver.StreamRequestHandler):
    def handle(self):
        self.request.settimeout(150)
        while True:
            raw = self.rfile.readline(481)
            if len(raw) > 480 or not raw.endswith(b"\n"):
                return
            try:
                out = json.dumps(
                    dict(ok=True, result=self.server.gateway.query(json.loads(raw))),
                    allow_nan=False,
                    separators=(",", ":"),
                ).encode()
            except Exception:
                out = b'{"ok":false,"error":"request_not_available"}'
            self.wfile.write(out + b"\n")


def main():
    root = Path("/srv/seat-b")
    if (
        not sys.platform.startswith("linux")
        or os.geteuid() == 0
        or os.environ.get("LISTEN_PID") != str(os.getpid())
        or os.environ.get("LISTEN_FDS") != "1"
    ):
        raise SystemExit("Requires the local systemd socket")
    sys.path.insert(0, str(root / release))
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    import ecs_vision
    from cycle import SharedCycle

    logging.basicConfig(level=logging.INFO, format="%(message)s")

    class Service(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
        daemon_threads = True

        def process_request(self, request, client_address):
            if not limit.acquire(blocking=False):
                self.shutdown_request(request)
                return
            try:
                super().process_request(request, client_address)
            except BaseException:
                limit.release()
                raise

        def process_request_thread(self, *a):
            try:
                super().process_request_thread(*a)
            finally:
                limit.release()

        def handle_error(self, *a):
            pass

    with Service("/run/campus-ten.sock", Peer, bind_and_activate=False) as server:
        server.socket.close()
        server.socket = socket.socket(fileno=3)
        server.gateway = SharedCycle(Gateway(ecs_vision.load(), lookahead=False)).start()
        try:
            server.serve_forever()
        finally:
            server.gateway.close()


if __name__ == "__main__":
    main()
