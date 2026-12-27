"""Local A-eligibility stub for NFR runs of governance-service.

Returns AVAILABLE for any room/date/slot so feedback submission load can be
measured without the A service. Echoes X-Trace-Id and satisfies the strict
response schema expected by ResourceEligibilityClient.
"""
from __future__ import annotations

import argparse
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlparse

HTTP_OK = 200
HTTP_NOT_FOUND = 404
DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 28091
ELIGIBILITY_PATH_PARTS = 6


class Handler(BaseHTTPRequestHandler):
    """HTTP handler exposing /health and IF-A-02 eligibility stub responses."""

    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args: object) -> None:
        """Suppress default request logging to keep load-test output clean."""
        return

    def do_GET(self) -> None:  # noqa: N802
        """Serve the eligibility stub for GET requests."""
        parsed = urlparse(self.path)
        if parsed.path == "/health":
            self._send(HTTP_OK, {"status": "UP"})
            return
        parts = parsed.path.strip("/").split("/")
        if (
            len(parts) == ELIGIBILITY_PATH_PARTS
            and parts[:4] == ["api", "v1", "resource", "rooms"]
            and parts[5] == "eligibility"
        ):
            room_id = parts[4]
            query_params = parse_qs(parsed.query)
            date = (query_params.get("date") or [""])[0]
            slot = (query_params.get("slot") or [""])[0]
            trace_id = self.headers.get("X-Trace-Id", "")
            body = {
                "code": 0,
                "message": "ok",
                "traceId": trace_id,
                "data": {
                    "roomId": room_id,
                    "date": date,
                    "slot": slot,
                    "periodPair": "3-4",
                    "eligibility": "AVAILABLE",
                    "reason": None,
                    "noticeVersion": "NTC-NFR-STUB-0001",
                    "ruleVersion": "V1",
                    "validFrom": "2026-12-16T00:00:00Z",
                    "validTo": "2026-12-17T00:00:00Z",
                },
            }
            self._send(HTTP_OK, body, trace_id)
            return
        self._send(
            HTTP_NOT_FOUND,
            {"code": 40401, "message": "not found", "traceId": "", "data": None},
        )

    def _send(self, status: int, body: dict[str, Any], trace_id: str = "") -> None:
        """Write a JSON response with optional X-Trace-Id echo."""
        raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        if trace_id:
            self.send_header("X-Trace-Id", trace_id)
        self.end_headers()
        self.wfile.write(raw)


def main() -> None:
    """Start the eligibility stub HTTP server."""
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default=DEFAULT_HOST)
    parser.add_argument("--port", type=int, default=DEFAULT_PORT)
    args = parser.parse_args()
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    print(f"eligibility stub listening on {args.host}:{args.port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
