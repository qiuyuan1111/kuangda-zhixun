"""One Linux worker shared across restricted SSH connections. Never export video or JPEG."""

import json
import os
import socket
import socketserver
import sys
import threading
import time
from pathlib import Path

release = "vision-62bd5dd3f0abbc2c"
root = Path("/srv/seat-b")
if (
    os.geteuid() == 0
    or os.environ.get("LISTEN_PID") != str(os.getpid())
    or os.environ.get("LISTEN_FDS") != "1"
):
    raise SystemExit("Requires the local systemd socket")
sys.path.insert(0, str(root / release))
import ecs_vision as worker  # noqa: E402

lock = threading.Lock()
limit = threading.BoundedSemaphore(10)
# Reuse an identical decoded video point only when two clients ask in the same burst.
recent = {}


def query(q):
    if type(q) is not dict or set(q) - {"op", "ref", "n"}:
        raise ValueError()
    if q.get("op") == "health":
        return dict(worker.handle({"op": "health"}), pictures=False)
    ref, n = q.get("ref"), q.get("n")
    if q.get("op") != "infer" or ref not in worker.spec.media or type(n) is not int or not 0 <= n < 20:
        raise ValueError()
    with lock:
        key = (ref, n)
        if key in recent and time.monotonic() - recent[key][0] < 4:
            return dict(recent[key][1], reused=True)
        data = worker.handle({"op": "infer", "ref": ref, "n": n})
        result = {
            field: data[field]
            for field in ["ref", "n", "seq", "media", "captured", "preview", "model", "elapsed", "rows"]
        }
        recent[key] = time.monotonic(), result
        return result


class Peer(socketserver.StreamRequestHandler):
    def handle(self):
        self.request.settimeout(150)
        while True:
            raw = self.rfile.readline(481)
            if len(raw) > 480 or not raw.endswith(b"\n"):
                return
            try:
                out = json.dumps(
                    dict(ok=True, result=query(json.loads(raw))), allow_nan=False, separators=(",", ":")
                ).encode()
            except Exception:
                out = b'{"ok":false,"error":"request_not_available"}'
            self.wfile.write(out + b"\n")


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


server = Service("/run/campus-ten.sock", Peer, bind_and_activate=False)
server.socket.close()
server.socket = socket.socket(fileno=3)
server.serve_forever()
