#!/usr/bin/env python3
"""seed_cumt_resources.py 回归测试：409 冲突回读核验与 --rooms 楼栋范围（标准库 unittest + 本地 mock HTTP）。"""

from __future__ import annotations

import contextlib
import copy
import importlib.util
import io
import json
import os
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

SCRIPTS_DIR = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("seed_cumt_resources", SCRIPTS_DIR / "seed_cumt_resources.py")
seed = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(seed)

BASE_DATASET = {
    "buildings": [
        {
            "buildingId": "B2",
            "buildingName": "博学楼2号楼",
            "buildingType": "TEACHING",
            "academicBuildingCode": "博2",
            "campus": "南湖校区",
        },
        {
            "buildingId": "B3",
            "buildingName": "博学楼3号楼",
            "buildingType": "TEACHING",
            "academicBuildingCode": "博3",
            "campus": "南湖校区",
        },
    ],
    "classrooms": [
        {
            "roomId": "B2-A302",
            "buildingId": "B2",
            "floor": 3,
            "roomNo": "A302",
            "academicVenueName": "博2-A302",
            "venueCategory": "公用多媒体",
            "academicSeatCount": 60,
            "hasLayout": True,
        },
        {
            "roomId": "B3-A101",
            "buildingId": "B3",
            "floor": 1,
            "roomNo": "A101",
            "academicVenueName": "博3-A101",
            "venueCategory": "公用多媒体",
            "academicSeatCount": 60,
            "hasLayout": True,
        },
    ],
}

STATE: dict[str, object] = {"scenario": "", "posts": []}


def _room_item(room: dict[str, object], floor_override: int | None = None) -> dict[str, object]:
    return {
        "roomId": room["roomId"],
        "buildingId": room["buildingId"],
        "buildingName": "mock",
        "floor": floor_override if floor_override is not None else room["floor"],
        "roomNo": room["roomNo"],
        "venueCategory": room["venueCategory"],
    }


class _MockHandler(BaseHTTPRequestHandler):
    def log_message(self, *args: object) -> None:
        pass

    def _send(self, status: int, payload: dict[str, object]) -> None:
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self) -> None:  # noqa: N802
        path = urlparse(self.path).path
        scenario = str(STATE["scenario"])
        if path == "/api/v1/resource/buildings":
            items = [
                {
                    "buildingId": b["buildingId"],
                    "buildingName": b["buildingName"],
                    "buildingType": b["buildingType"],
                }
                for b in BASE_DATASET["buildings"]
            ]
            self._send(200, {"code": 0, "message": "ok", "traceId": "t", "data": {"items": items}})
            return
        if path == "/api/v1/resource/rooms":
            building_id = parse_qs(urlparse(self.path).query).get("building", [""])[0]
            rooms = [r for r in BASE_DATASET["classrooms"] if r["buildingId"] == building_id]
            floor_override = 9 if scenario == "room_exposed_mismatch" and rooms else None
            items = [_room_item(r, floor_override if i == 0 else None) for i, r in enumerate(rooms)]
            self._send(
                200,
                {
                    "code": 0,
                    "message": "ok",
                    "traceId": "t",
                    "data": {"items": items, "total": len(items), "page": 1, "pageSize": 100},
                },
            )
            return
        if path.endswith("/layouts"):
            room_id = path.split("/")[-2]
            layout = seed.generate_three_zone_layout(room_id, 60)
            summary = "旧布局摘要" if scenario == "layout_summary_mismatch" else layout["changeSummary"]
            self._send(
                200,
                {
                    "code": 0,
                    "message": "ok",
                    "traceId": "t",
                    "data": {
                        "roomId": room_id,
                        "items": [
                            {
                                "layoutVersion": 1,
                                "capacity": len(layout["seats"]),
                                "status": "PUBLISHED",
                                "changeSummary": summary,
                                "publishedAt": "2026-12-17T10:00:00+08:00",
                            }
                        ],
                    },
                },
            )
            return
        if path.endswith("/layout"):
            room_id = path.split("/")[-2]
            layout = seed.generate_three_zone_layout(room_id, 60)
            self._send(
                200,
                {
                    "code": 0,
                    "message": "ok",
                    "traceId": "t",
                    "data": {
                        "roomId": room_id,
                        "layoutVersion": 1,
                        "capacity": len(layout["seats"]),
                        "gridRows": layout["gridRows"],
                        "gridCols": layout["gridCols"],
                        "seats": layout["seats"],
                        "publishedAt": "2026-12-17T10:00:00+08:00",
                    },
                },
            )
            return
        self._send(404, {"code": 40401, "message": "not found", "traceId": "t"})

    def do_POST(self) -> None:  # noqa: N802
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length else b"{}"
        try:
            payload = json.loads(raw.decode("utf-8"))
        except json.JSONDecodeError:
            payload = {}
        path = urlparse(self.path).path
        posts = STATE["posts"]
        if isinstance(posts, list):
            posts.append({"path": path, "payload": payload})

        scenario = str(STATE["scenario"])
        status = 200
        if path == "/api/v1/resource/buildings" and scenario == "building_hidden_field":
            status = 409
        if path == "/api/v1/resource/rooms" and scenario in (
            "academic_venue_name_only_change",
            "room_exposed_mismatch",
        ):
            status = 409
        if path.endswith("/layouts") and scenario in (
            "layout_409_verified",
            "layout_summary_mismatch",
            "rooms_scope",
        ):
            status = 409
        if status == 409:
            self._send(409, {"code": 40901, "message": "conflict", "traceId": "t"})
        else:
            self._send(200, {"code": 0, "message": "ok", "traceId": "t", "data": {"roomId": "mock"}})


class SeedConflictVerificationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _MockHandler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base_url = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.shutdown()
        cls.server.server_close()

    def setUp(self) -> None:
        STATE["scenario"] = ""
        STATE["posts"] = []

    def _run(self, scenario: str, dataset: dict[str, object] | None = None,
             extra_args: tuple[str, ...] = ()) -> tuple[int, str, str, list[dict[str, object]]]:
        STATE["scenario"] = scenario
        STATE["posts"] = []
        actual_dataset = copy.deepcopy(BASE_DATASET if dataset is None else dataset)
        with tempfile.TemporaryDirectory() as tmp:
            data_path = Path(tmp) / "data.json"
            data_path.write_text(json.dumps(actual_dataset, ensure_ascii=False), encoding="utf-8")
            os.environ["RESOURCE_ADMIN_TOKEN"] = "test-token"
            old_argv = sys.argv
            sys.argv = [
                "seed_cumt_resources.py",
                "--apply",
                "--data",
                str(data_path),
                "--base-url",
                self.base_url,
                *extra_args,
            ]
            out, err = io.StringIO(), io.StringIO()
            try:
                with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                    code = seed.main()
            finally:
                sys.argv = old_argv
        posts = STATE["posts"]
        return code, out.getvalue(), err.getvalue(), list(posts) if isinstance(posts, list) else []

    def test_layout_409_with_all_fields_verified_is_skipped(self) -> None:
        code, out, err, posts = self._run("layout_409_verified")
        self.assertEqual(0, code, err)
        self.assertIn("409 已核验一致", out)
        self.assertTrue(any(str(p["path"]).endswith("/B2-A302/layouts") for p in posts))

    def test_room_409_with_only_academic_venue_name_changed_stops_before_layout(self) -> None:
        dataset = copy.deepcopy(BASE_DATASET)
        dataset["classrooms"][0]["academicVenueName"] = "博2-A302-新名"  # type: ignore[index]
        code, out, err, posts = self._run("academic_venue_name_only_change", dataset=dataset)
        self.assertNotEqual(0, code)
        self.assertIn("academicVenueName", err)
        self.assertIn("停止", err)
        self.assertFalse(any(str(p["path"]).endswith("/layouts") for p in posts), "不得继续发布布局")

    def test_building_409_with_hidden_field_change_stops_before_room(self) -> None:
        dataset = copy.deepcopy(BASE_DATASET)
        dataset["buildings"][0]["academicBuildingCode"] = "博2-新"  # type: ignore[index]
        code, out, err, posts = self._run("building_hidden_field", dataset=dataset)
        self.assertNotEqual(0, code)
        self.assertIn("academicBuildingCode", err)
        self.assertFalse(any(p["path"] == "/api/v1/resource/rooms" for p in posts), "不得继续写入教室")

    def test_room_409_with_exposed_field_mismatch_fails(self) -> None:
        code, out, err, posts = self._run("room_exposed_mismatch")
        self.assertNotEqual(0, code)
        self.assertIn("与期望不一致", err)
        self.assertFalse(any(str(p["path"]).endswith("/layouts") for p in posts), "不得继续发布布局")

    def test_layout_409_change_summary_mismatch_fails(self) -> None:
        code, out, err, posts = self._run("layout_summary_mismatch")
        self.assertNotEqual(0, code)
        self.assertIn("changeSummary", err)

    def test_rooms_scope_only_writes_selected_building(self) -> None:
        code, out, err, posts = self._run("rooms_scope", extra_args=("--rooms", "B3-A101"))
        self.assertEqual(0, code, err)
        building_posts = [p for p in posts if p["path"] == "/api/v1/resource/buildings"]
        room_posts = [p for p in posts if p["path"] == "/api/v1/resource/rooms"]
        layout_posts = [p for p in posts if str(p["path"]).endswith("/layouts")]
        self.assertEqual(1, len(building_posts))
        self.assertEqual("B3", building_posts[0]["payload"]["buildingId"])  # type: ignore[index]
        self.assertEqual(["B3-A101"], [p["payload"]["roomId"] for p in room_posts])  # type: ignore[index]
        self.assertEqual(1, len(layout_posts))


if __name__ == "__main__":
    unittest.main(verbosity=2)
