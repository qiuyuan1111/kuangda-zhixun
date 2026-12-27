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
from typing import Any
from urllib.parse import parse_qs, urlparse

SCRIPTS_DIR = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location(
    "seed_cumt_resources", SCRIPTS_DIR / "seed_cumt_resources.py"
)
assert SPEC is not None and SPEC.loader is not None
seed = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(seed)

BASE_DATASET: dict[str, list[dict[str, Any]]] = {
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
            posts.append({
                "path": path,
                "payload": payload,
                "idempotencyKey": self.headers.get("Idempotency-Key"),
            })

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
            self._send(
                200, {"code": 0, "message": "ok", "traceId": "t", "data": {"roomId": "mock"}}
            )


class SeedConflictVerificationTest(unittest.TestCase):
    server: ThreadingHTTPServer
    thread: threading.Thread
    base_url: str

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

    def _run(self, scenario: str, dataset: dict[str, Any] | None = None,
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
        self.assertEqual(
            ["B3-A101"], [p["payload"]["roomId"] for p in room_posts]  # type: ignore[index]
        )
        self.assertEqual(1, len(layout_posts))

    def test_rooms_scope_includes_non_teaching_buildings_by_default(self) -> None:
        dataset = copy.deepcopy(BASE_DATASET)
        dataset["buildings"].extend([
            {
                "buildingId": "DORM-MEI",
                "buildingName": "梅苑学生公寓",
                "buildingType": "DORM",
                "academicBuildingCode": None,
                "campus": "南湖校区",
            },
            {
                "buildingId": "CAN-01",
                "buildingName": "第一食堂",
                "buildingType": "CANTEEN",
                "academicBuildingCode": None,
                "campus": "南湖校区",
            },
        ])
        code, out, err, posts = self._run(
            "rooms_scope", dataset=dataset, extra_args=("--rooms", "B3-A101")
        )
        self.assertEqual(0, code, err)
        building_ids = [
            p["payload"]["buildingId"]  # type: ignore[index]
            for p in posts
            if p["path"] == "/api/v1/resource/buildings"
        ]
        room_ids = [
            p["payload"]["roomId"]  # type: ignore[index]
            for p in posts
            if p["path"] == "/api/v1/resource/rooms"
        ]
        self.assertEqual(["B3", "DORM-MEI", "CAN-01"], building_ids)
        self.assertEqual(["B3-A101"], room_ids)

    def test_rooms_scope_only_room_buildings_excludes_non_teaching(self) -> None:
        dataset = copy.deepcopy(BASE_DATASET)
        dataset["buildings"].extend([
            {
                "buildingId": "DORM-MEI",
                "buildingName": "梅苑学生公寓",
                "buildingType": "DORM",
                "academicBuildingCode": None,
                "campus": "南湖校区",
            },
            {
                "buildingId": "CAN-01",
                "buildingName": "第一食堂",
                "buildingType": "CANTEEN",
                "academicBuildingCode": None,
                "campus": "南湖校区",
            },
        ])
        code, out, err, posts = self._run(
            "rooms_scope",
            dataset=dataset,
            extra_args=("--rooms", "B3-A101", "--only-room-buildings"),
        )
        self.assertEqual(0, code, err)
        building_ids = [
            p["payload"]["buildingId"]  # type: ignore[index]
            for p in posts
            if p["path"] == "/api/v1/resource/buildings"
        ]
        self.assertEqual(["B3"], building_ids)

    def test_only_room_buildings_without_rooms_is_rejected(self) -> None:
        code, _, err, posts = self._run("rooms_scope", extra_args=("--only-room-buildings",))
        self.assertEqual(2, code)
        self.assertIn("--only-room-buildings", err)
        self.assertIn("--rooms", err)
        self.assertEqual([], posts)


class RealLayoutCalibrationTest(unittest.TestCase):
    dataset: dict[str, Any]
    rooms_by_id: dict[str, dict[str, Any]]
    EXPECTED_VERIFIED_COUNTS = {
        "B5-B105": 60,
        "B4-C401": 70,
        "B4-C104": 70,
        "B4-C304": 70,
        "B2-B204": 110,
        "B2-A302": 110,
        "B3-A103": 137,
        "B3-B102": 137,
        "B4-A501": 141,
        "B1-A301": 170,
        "B2-C201": 211,
    }

    EXPECTED_SAMPLES = {
        "B5-B105": "B5-B105_60_verified.json",
        "B4-C401": "B4-C401_70_verified.json",
        "B4-C104": "B4-C104_70_verified.json",
        "B2-B204": "B2-B204_110_verified.json",
        "B2-A302": "B2-A302_110_verified.json",
        "B3-A103": "B3-A103_137_verified.json",
        "B3-B102": "B3-B102_137_verified.json",
        "B4-A501": "B4-A501_141_verified.json",
        "B1-A301": "B1-A301_170_verified.json",
        "B2-C201": "B2-C201_211_verified.json",
        "B2-C302": "B2-C302_300.json",
    }

    @classmethod
    def setUpClass(cls) -> None:
        raw_text = (SCRIPTS_DIR / "cumt_nanhu_rooms.json").read_text(encoding="utf-8")
        cls.dataset = json.loads(raw_text)
        cls.rooms_by_id = {r["roomId"]: r for r in cls.dataset["classrooms"]}

    def test_all_tier_specs_match_declared_capacity(self) -> None:
        for capacity, spec_rows in seed.TIER_SPECS.items():
            self.assertEqual(capacity, seed.spec_seat_count(spec_rows), f"档位 {capacity} 座位数不一致")

    def test_verified_room_specs_exact_counts_and_invariants(self) -> None:
        self.assertEqual(set(self.EXPECTED_VERIFIED_COUNTS), set(seed.VERIFIED_ROOM_SPECS))
        for room_id, expected_count in self.EXPECTED_VERIFIED_COUNTS.items():
            room = self.rooms_by_id[room_id]
            layout = seed.generate_three_zone_layout(room_id, room["academicSeatCount"])
            self.assertEqual(expected_count, len(layout["seats"]), f"{room_id} 实测座位数不匹配")
            self.assertEqual(seed.LAYOUT_CONTRACT_KEYS, set(layout.keys()))
            self.assertIn("实拍逐室校准布局", layout["changeSummary"])
            self.assertLessEqual(len(layout["changeSummary"]), 255)
            seed.validate_layout(room_id, expected_count, layout)

            # 校验门道切口排仍保留合法两列纵向过道，无座位落入过道列
            rows = seed.expand_spec_rows(seed.VERIFIED_ROOM_SPECS[room_id]["rows"])
            max_left = max(left for left, _, _ in rows)
            max_center = max(center for _, center, _ in rows)
            aisle_cols = {max_left + 1, max_left + max_center + 2}
            for seat in layout["seats"]:
                self.assertNotIn(seat["col"], aisle_cols, f"{room_id} 座位落入过道列: {seat}")

    def test_b_four_rooms_exact_coords_and_distinct_pos_ids(self) -> None:
        expected_b_grids = {
            "B2-B204": (9, 16, 110),
            "B3-A103": (11, 15, 137),
            "B3-B102": (11, 15, 137),
            "B4-C104": (7, 12, 70),
        }
        layouts = {}
        for rid, (g_rows, g_cols, cap) in expected_b_grids.items():
            seat_count = self.rooms_by_id[rid]["academicSeatCount"]
            layout = seed.generate_three_zone_layout(rid, seat_count)
            actual_shape = (layout["gridRows"], layout["gridCols"], len(layout["seats"]))
            self.assertEqual((g_rows, g_cols, cap), actual_shape)
            layouts[rid] = layout

        # B2-B204 首排两侧后移 1 排：第 1 排仅 M(6..11)，第 8~9 排仅 M(6..11)+R(13..16)
        b204_coords = {(s["row"], s["col"]) for s in layouts["B2-B204"]["seats"]}
        expected_row1 = {(1, c) for c in range(6, 12)}
        expected_row8 = {(8, c) for c in (*range(6, 12), *range(13, 17))}
        expected_row9 = {(9, c) for c in (*range(6, 12), *range(13, 17))}
        self.assertEqual(expected_row1, {rc for rc in b204_coords if rc[0] == 1})
        self.assertEqual(expected_row8, {rc for rc in b204_coords if rc[0] == 8})
        self.assertEqual(expected_row9, {rc for rc in b204_coords if rc[0] == 9})

        # B3-A103 与 B3-B102 必须拥有完全独立的 posId 集合
        a103_pids = {s["posId"] for s in layouts["B3-A103"]["seats"]}
        b102_pids = {s["posId"] for s in layouts["B3-B102"]["seats"]}
        self.assertTrue(a103_pids.isdisjoint(b102_pids))

    def test_supplement_tier_change_summary_distinction(self) -> None:
        self.assertIn("含补足座", seed.generate_three_zone_layout("B4-C102", 72)["changeSummary"])
        self.assertIn("含补足座", seed.generate_three_zone_layout("B3-A101", 140)["changeSummary"])
        self.assertNotIn("含补足座", seed.generate_three_zone_layout("B2-A301", 110)["changeSummary"])
        self.assertNotIn("含补足座", seed.generate_three_zone_layout("B1-A203", 170)["changeSummary"])

    def test_synthetic_capacity_does_not_trigger_verified_override(self) -> None:
        layout = seed.generate_three_zone_layout("B2-A302", 60)
        self.assertEqual(60, len(layout["seats"]))
        self.assertIn("实拍校准三区两过道基准布局", layout["changeSummary"])

    def test_full_dataset_layouts_and_coverage(self) -> None:
        generated = {}
        verified_tier_rooms = 0
        for room in self.dataset["classrooms"]:
            if room.get("hasLayout") and room["academicSeatCount"] > 0:
                layout = seed.generate_three_zone_layout(room["roomId"], room["academicSeatCount"])
                generated[room["roomId"]] = layout
                self.assertEqual(seed.LAYOUT_CONTRACT_KEYS, set(layout.keys()))
                self.assertLessEqual(len(layout["changeSummary"]), 255)
                if room["academicSeatCount"] in seed.CAMERA_VERIFIED_TIERS:
                    verified_tier_rooms += 1
        self.assertEqual(242, len(generated))
        self.assertEqual(212, verified_tier_rooms)

    def test_exported_sample_layouts_match_generator(self) -> None:
        sample_dir = SCRIPTS_DIR / "sample_layouts"
        actual_files = {p.name for p in sample_dir.glob("*.json")}
        self.assertEqual(set(self.EXPECTED_SAMPLES.values()), actual_files)
        for room_id, filename in self.EXPECTED_SAMPLES.items():
            exported = json.loads((sample_dir / filename).read_text(encoding="utf-8"))
            seat_count = self.rooms_by_id[room_id]["academicSeatCount"]
            expected = {"roomId": room_id, **seed.generate_three_zone_layout(room_id, seat_count)}
            self.assertEqual(expected, exported, f"样例文件 {filename} 与当前脚本输出不一致")


class ReplayLayoutPortTest(unittest.TestCase):
    """--replay-layouts 移植回归测试：分区解析、位置映射、导出、本机限制与幂等键。"""

    server: ThreadingHTTPServer
    thread: threading.Thread
    base_url: str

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

    def _run_cli(
        self, args: list[str]
    ) -> tuple[int, str, str, list[dict[str, object]]]:
        STATE["posts"] = []
        old_argv = sys.argv
        sys.argv = ["seed_cumt_resources.py", *args]
        out, err = io.StringIO(), io.StringIO()
        try:
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                code = seed.main()
        finally:
            sys.argv = old_argv
        posts = STATE["posts"]
        return code, out.getvalue(), err.getvalue(), list(posts) if isinstance(posts, list) else []

    def test_load_generate_and_position_map(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            replay_file = Path(tmp) / "replay.json"
            replay_file.write_text(
                json.dumps({"B2-B204": [[1, 0, 6, 0], [6, 4, 6, 4], [2, 4, 6, 0]]}),
                encoding="utf-8",
            )
            loaded = seed.load_replay_layouts(replay_file)
            self.assertEqual(9, len(loaded["B2-B204"]))
            layout = seed.generate_three_zone_layout("B2-B204", 110, replay_rows=loaded["B2-B204"])
            self.assertEqual(9, layout["gridRows"])
            self.assertEqual(16, layout["gridCols"])
            self.assertEqual(110, len(layout["seats"]))
            self.assertIn("隔离回放布局（110 座，9 排，教务台账不变）", layout["changeSummary"])
            positions = seed.replay_position_map(layout)
            self.assertEqual(110, len(positions))
            self.assertEqual("M01-01", positions["P-B2B204-V1-0111"])
            self.assertEqual("M01-06", positions["P-B2B204-V1-0106"])
            self.assertEqual("R01-01", positions["P-B2B204-V1-0204"])
            self.assertEqual("W01-01", positions["P-B2B204-V1-0216"])

    def test_load_replay_layouts_rejects_invalid_inputs(self) -> None:
        invalid_payloads = [
            "{}",
            '{"B2-B204": [[1, 2, 3, 4]], "B2-B204": [[1, 2, 3, 4]]}',
            '{" ": [[1, 2, 3, 4]]}',
            '{"B2-B204": []}',
            '{"B2-B204": [[1, 2, 3]]}',
            '{"B2-B204": [[true, 2, 3, 4]]}',
            '{"B2-B204": [[2, 0, 0, 0]]}',
            '{"B2-B204": [[2, 0, 6, 4]]}',
            '{"B2-B204": [[100, 1, 1, 1]]}',
            '{"B2-B204": [[1, 30, 40, 30]]}',
        ]
        with tempfile.TemporaryDirectory() as tmp:
            for idx, raw in enumerate(invalid_payloads):
                path = Path(tmp) / f"bad_{idx}.json"
                path.write_text(raw, encoding="utf-8")
                with self.assertRaises(ValueError, msg=raw):
                    seed.load_replay_layouts(path)

    def test_cli_dry_run_export_and_mixed_rooms(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            replay_file = Path(tmp) / "replay.json"
            export_dir = Path(tmp) / "out"
            replay_file.write_text(
                json.dumps({"B2-B204": [[1, 0, 6, 0], [6, 4, 6, 4], [2, 4, 6, 0]]}),
                encoding="utf-8",
            )
            code, out, err, _ = self._run_cli([
                "--dry-run",
                "--replay-layouts",
                str(replay_file),
                "--rooms",
                "B2-B204,B5-B105",
                "--export-samples",
                str(export_dir),
            ])
            self.assertEqual(0, code, err)
            self.assertIn("回放布局 1 间，未计入实拍校准数量", out)
            self.assertIn("逐室校准 1 间", out)
            self.assertIn("{60: 1}", out)
            self.assertNotIn("110:", out)
            self.assertTrue((export_dir / "B2-B204_replay_layout.json").exists())
            self.assertTrue((export_dir / "B2-B204_replay_positions.json").exists())
            self.assertTrue((export_dir / "B5-B105_60_verified.json").exists())
            self.assertFalse((export_dir / "B2-B204_110_verified.json").exists())

    def test_cli_rejects_bad_scope_and_non_local_apply(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            zero_file = Path(tmp) / "zero.json"
            zero_file.write_text(json.dumps({"B1-A701": [[1, 2, 2, 2]]}), encoding="utf-8")
            code, _, err, _ = self._run_cli(["--dry-run", "--replay-layouts", str(zero_file)])
            self.assertEqual(2, code)
            self.assertIn("台账外或没有布局", err)

            valid_file = Path(tmp) / "valid.json"
            valid_file.write_text(json.dumps({"B2-B204": [[1, 2, 2, 2]]}), encoding="utf-8")
            code2, _, err2, _ = self._run_cli([
                "--dry-run",
                "--replay-layouts",
                str(valid_file),
                "--rooms",
                "B5-B105",
            ])
            self.assertEqual(2, code2)
            self.assertIn("未选中任何回放教室", err2)

            os.environ["RESOURCE_ADMIN_TOKEN"] = "test-token"
            for ok_url in (
                "http://127.0.0.1:8081",
                "http://localhost:8081",
                "http://[::1]:8081",
            ):
                self.assertTrue(seed._is_local_replay_endpoint(ok_url), ok_url)
            for bad_host_url in (
                "http://127.0.0.1.evil.com:8081",
                "http://192.168.1.1:8081",
                "http://localhost@evil.com:8081",
            ):
                self.assertFalse(seed._is_local_replay_endpoint(bad_host_url), bad_host_url)
            for bad_url in (
                "http://10.0.0.5:8081",
                "http://127.0.0.1:8081/prefix",
                "http://127.0.0.1.evil.com:8081",
                "http://192.168.1.1:8081",
                "http://localhost@evil.com:8081",
            ):
                code3, _, err3, _ = self._run_cli([
                    "--apply",
                    "--replay-layouts",
                    str(valid_file),
                    "--base-url",
                    bad_url,
                ])
                self.assertEqual(2, code3, bad_url)
                self.assertIn("仅允许向本机隔离测试服务初始化", err3)

    def test_cli_apply_uses_distinct_replay_idempotency_key(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            data_path = Path(tmp) / "data.json"
            replay_file = Path(tmp) / "replay.json"
            data_path.write_text(json.dumps(BASE_DATASET, ensure_ascii=False), encoding="utf-8")
            replay_file.write_text(json.dumps({"B2-A302": [[6, 2, 6, 2]]}), encoding="utf-8")
            os.environ["RESOURCE_ADMIN_TOKEN"] = "test-token"
            code, _, err, posts = self._run_cli([
                "--apply",
                "--data",
                str(data_path),
                "--replay-layouts",
                str(replay_file),
                "--rooms",
                "B2-A302,B3-A101",
                "--base-url",
                self.base_url,
            ])
            self.assertEqual(0, code, err)
            layout_keys = {
                str(p["path"]): str(p["idempotencyKey"])
                for p in posts
                if str(p["path"]).endswith("/layouts")
            }
            self.assertEqual(
                "seed-replay-layout-B2-A302-v1",
                layout_keys["/api/v1/resource/rooms/B2-A302/layouts"],
            )
            self.assertEqual(
                "seed-layout-B3-A101-v1",
                layout_keys["/api/v1/resource/rooms/B3-A101/layouts"],
            )

    def test_replay_layouts_apply_keeps_non_teaching_buildings(self) -> None:
        dataset = copy.deepcopy(BASE_DATASET)
        dataset["buildings"].extend([
            {
                "buildingId": "DORM-MEI",
                "buildingName": "梅苑学生公寓",
                "buildingType": "DORM",
                "academicBuildingCode": None,
                "campus": "南湖校区",
            },
            {
                "buildingId": "CAN-01",
                "buildingName": "第一食堂",
                "buildingType": "CANTEEN",
                "academicBuildingCode": None,
                "campus": "南湖校区",
            },
        ])
        with tempfile.TemporaryDirectory() as tmp:
            data_path = Path(tmp) / "data.json"
            replay_file = Path(tmp) / "replay.json"
            data_path.write_text(json.dumps(dataset, ensure_ascii=False), encoding="utf-8")
            replay_file.write_text(json.dumps({"B2-A302": [[6, 2, 6, 2]]}), encoding="utf-8")
            os.environ["RESOURCE_ADMIN_TOKEN"] = "test-token"
            code, _, err, posts = self._run_cli([
                "--apply",
                "--data",
                str(data_path),
                "--replay-layouts",
                str(replay_file),
                "--rooms",
                "B2-A302",
                "--base-url",
                self.base_url,
            ])
            self.assertEqual(0, code, err)
            building_ids = [
                p["payload"]["buildingId"]  # type: ignore[index]
                for p in posts
                if p["path"] == "/api/v1/resource/buildings"
            ]
            self.assertEqual(["B2", "DORM-MEI", "CAN-01"], building_ids)
            layout_keys = {
                str(p["path"]): str(p["idempotencyKey"])
                for p in posts
                if str(p["path"]).endswith("/layouts")
            }
            self.assertEqual(
                {"/api/v1/resource/rooms/B2-A302/layouts": "seed-replay-layout-B2-A302-v1"},
                layout_keys,
            )


if __name__ == "__main__":
    unittest.main(verbosity=2)
