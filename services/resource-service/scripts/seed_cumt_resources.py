#!/usr/bin/env python3
"""
矿大南湖校区楼栋、教室台账与三区两过道无编号座位布局参考初始化脚本。

用途：
1. --dry-run（默认安全检查）：读取 cumt_nanhu_rooms.json，为全部有效教室生成三区两过道无编号布局并做严格契约自检；
2. --export-samples <dir>：导出典型规格样例布局 JSON（60 / 110 / 170 / 300 座等），供 B/D 模块对账；
3. --apply：通过环境变量 RESOURCE_ADMIN_TOKEN 调用本服务 A-API-13 / A-API-14 / A-API-16 幂等写入库（严禁硬编码凭据）。
4. --replay-layouts <file>：独立测试库按外部标定生成首版布局，导出布局和对应的位置映射，不修改原台账。
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.request
from collections import Counter
from decimal import Decimal, InvalidOperation
from pathlib import Path
from typing import Any
from urllib.parse import quote, urlsplit

# 实拍校准档位集合（覆盖 cumt_nanhu_rooms.json 中 212 / 242 间 = 87.6%）
CAMERA_VERIFIED_TIERS: frozenset[int] = frozenset({60, 70, 72, 110, 140, 141, 170, 211})

# 需通过补足座/补足排对齐教务核定额的未拍教室档位（changeSummary 显式区分）
SUPPLEMENT_ROW_TIERS: frozenset[int] = frozenset({72, 140})

# 配合 --rooms 时默认一并写入的非教学楼类型（供模块 C 通过 IF-A-12 读取与地理编码）
NON_TEACHING_BUILDING_TYPES: frozenset[str] = frozenset({"DORM", "CANTEEN"})

# 契约允许的布局顶层字段（对齐 A-API-16 additionalProperties: false）
LAYOUT_CONTRACT_KEYS: frozenset[str] = frozenset({
    "baseLayoutVersion",
    "gridRows",
    "gridCols",
    "changeSummary",
    "seats",
})

# 各真实教务座位数规格对应的三区两过道排布：(row_count_repeat, left_cols, center_cols, right_cols)
# 统一俯视图视角：讲台朝上（y=0 顶侧），左 = 靠走廊墙（W）、中 = 中区（M）、右 = 靠窗侧（R），与模块 B 机位一致。
TIER_SPECS: dict[int, list[tuple[int, int, int, int]]] = {
    # --- 实拍校准档位（8 档，212 / 242 间 = 87.6%）---
    60: [(6, 2, 6, 2)],                                              # 平层，B5-B105 实测 60 座
    70: [(7, 2, 6, 2)],                                              # 平层，B4-C401 / B4-C104 实测 70 座
    72: [(6, 2, 6, 2), (1, 2, 8, 2)],                                # 平层，未拍室补足 2 座对齐教务 72 核定额
    110: [(1, 0, 6, 0), (6, 4, 6, 4), (2, 0, 6, 4)],  # 阶梯，B2-B204/B2-A302 对齐 B 标定 110 座
    140: [(9, 3, 7, 3), (2, 0, 7, 3), (1, 0, 3, 0)],  # 阶梯，未拍室按 137 座几何补足 3 座对齐 140
    141: [(1, 2, 6, 3), (8, 3, 6, 4), (2, 0, 6, 4), (1, 0, 6, 0)],   # 阶梯，B4-A501 实测精确 141 座
    170: [(1, 3, 8, 3), (9, 4, 8, 4), (1, 0, 8, 4)],  # 阶梯，B1-A301 空室核点精确 170 座
    211: [(4, 3, 8, 5), (7, 3, 9, 5), (2, 0, 9, 5)],                 # 大阶梯，B2-C201 实测 211 座
    # --- 未拍摄推断档位（6 档，30 / 242 间 = 12.4%，待实地/录播补充后升版）---
    144: [(12, 3, 6, 3)],
    209: [(11, 4, 11, 4)],
    230: [(1, 4, 12, 4), (10, 5, 11, 5)],
    233: [(10, 5, 11, 5), (1, 5, 13, 5)],
    300: [(15, 5, 10, 5)],
    333: [(12, 5, 12, 5), (3, 5, 13, 5)],
}

# 实拍全景人工复核与模块 B 机位标定联合确认的 11 间代表教室精确覆盖表
# 统一视角：讲台朝上，左=靠走廊墙(W)、中=中区(M)、右=靠窗侧(R)
VERIFIED_ROOM_SPECS: dict[str, dict[str, Any]] = {
    "B5-B105": {
        "registrarCapacity": 60,
        "floorType": "FLAT",
        "rows": [(6, 2, 6, 2)],
        "note": "平层实测60座",
    },
    "B4-C401": {
        "registrarCapacity": 70,
        "floorType": "FLAT",
        "rows": [(7, 2, 6, 2)],
        "note": "平层实测70座",
    },
    "B4-C104": {
        "registrarCapacity": 72,
        "floorType": "FLAT",
        "rows": [(7, 2, 6, 2)],
        "note": "平层实测70座（对齐B标定C104-v0.2，教务旧账72座）",
    },
    "B4-C304": {
        "registrarCapacity": 72,
        "floorType": "FLAT",
        "rows": [(7, 2, 6, 2)],
        "note": "平层实测70座（与B4-C104同构，教务旧账72座）",
    },
    "B2-B204": {
        "registrarCapacity": 110,
        "floorType": "STEPPED",
        "rows": [(1, 0, 6, 0), (6, 4, 6, 4), (2, 0, 6, 4)],
        "note": "阶梯实测110座（对齐B标定B204-2-v0.1，首排后移）",
    },
    "B2-A302": {
        "registrarCapacity": 110,
        "floorType": "STEPPED",
        "rows": [(1, 0, 6, 0), (6, 4, 6, 4), (2, 0, 6, 4)],
        "note": "阶梯实测110座（与B2-B204同构，首排后移）",
    },
    "B3-A103": {
        "registrarCapacity": 140,
        "floorType": "STEPPED",
        "rows": [(9, 3, 7, 3), (2, 0, 7, 3)],
        "note": "阶梯实测137座（对齐B标定A103-2-v0.1，教务旧账140座）",
    },
    "B3-B102": {
        "registrarCapacity": 140,
        "floorType": "STEPPED",
        "rows": [(9, 3, 7, 3), (2, 0, 7, 3)],
        "note": "阶梯校准137座（对齐B标定B102-2-v0.2及同楼B3-A103，教务旧账140座）",
    },
    "B4-A501": {
        "registrarCapacity": 141,
        "floorType": "STEPPED",
        "rows": [(1, 2, 6, 3), (8, 3, 6, 4), (2, 0, 6, 4), (1, 0, 6, 0)],
        "note": "阶梯实测141座",
    },
    "B1-A301": {
        "registrarCapacity": 170,
        "floorType": "STEPPED",
        "rows": [(1, 3, 8, 3), (9, 4, 8, 4), (1, 0, 8, 4)],
        "note": "阶梯实测170座（空室核点与教务一致）",
    },
    "B2-C201": {
        "registrarCapacity": 211,
        "floorType": "STEPPED",
        "rows": [(4, 3, 8, 5), (7, 3, 9, 5), (2, 0, 9, 5)],
        "note": "大阶梯实测211座",
    },
}


def expand_spec_rows(spec_rows: list[tuple[int, int, int, int]]) -> list[tuple[int, int, int]]:
    """将压缩排布规格展开为逐排 (左, 中, 右) 座位数列表。

    Args:
        spec_rows: 由 (重复排数, 左列数, 中列数, 右列数) 组成的规格列表。

    Returns:
        展开后的逐排三区列数列表。
    """
    rows: list[tuple[int, int, int]] = []
    for repeat, l_cnt, c_cnt, r_cnt in spec_rows:
        rows.extend([(l_cnt, c_cnt, r_cnt)] * repeat)
    return rows


def spec_seat_count(spec_rows: list[tuple[int, int, int, int]]) -> int:
    """计算三区排布规格对应的物理总座位数。

    Args:
        spec_rows: 由 (重复排数, 左列数, 中列数, 右列数) 组成的规格列表。

    Returns:
        物理总座位数。
    """
    return sum(repeat * (l_cnt + c_cnt + r_cnt) for repeat, l_cnt, c_cnt, r_cnt in spec_rows)


def expand_row_zones(capacity: int) -> list[tuple[int, int, int]]:
    """依据教务核定座位数返回逐排三区两过道列数分布。

    Args:
        capacity: 目标教室教务核定座位数。

    Returns:
        逐排 (左, 中, 右) 座位数列表。
    """
    if capacity in TIER_SPECS:
        return expand_spec_rows(TIER_SPECS[capacity])

    # 通用三区两过道回退算法（适用于自定义扩展教室）
    row_count = max(4, min(20, round((capacity / 1.4) ** 0.5)))
    base_per_row, extra = divmod(capacity, row_count)
    rows = []
    for idx in range(row_count):
        per_row = base_per_row + (1 if idx >= row_count - extra else 0)
        left = max(1, per_row // 4)
        right = max(1, per_row // 4)
        center = max(1, per_row - left - right)
        rows.append((left, center, right))
    return rows


def load_replay_layouts(path: Path) -> dict[str, list[tuple[int, int, int]]]:
    """读取独立回放环境的逐室分区排布 JSON。

    仅含教室及各排座区宽度，切勿使用图像坐标作为平面坐标。

    Args:
        path: 回放分区排布 JSON 文件路径。

    Returns:
        roomId 到逐排 (左, 中, 右) 座位数列表的映射。

    Raises:
        ValueError: JSON 结构、教室重复键、座区宽度或两位行列编号范围非法。
    """

    def unique_rooms(items: list[tuple[str, Any]]) -> dict[str, Any]:
        rooms = dict(items)
        if len(rooms) != len(items):
            raise ValueError("回放布局中有重复的教室编号")
        return rooms

    data = json.loads(path.read_text(encoding="utf-8-sig"), object_pairs_hook=unique_rooms)
    if not isinstance(data, dict) or not data:
        raise ValueError("回放布局必须是非空的教室字典")
    layouts: dict[str, list[tuple[int, int, int]]] = {}
    for room_id, blocks in data.items():
        if not isinstance(room_id, str) or not room_id.strip():
            raise ValueError("教室编号或排布为空")
        if not isinstance(blocks, list) or not blocks:
            raise ValueError("教室编号或排布为空")
        spec_blocks: list[tuple[int, int, int, int]] = []
        # 每段为 [连续排数, 窗侧, 中区, 门侧]。允许分区缺口，过道由生成器统一留出。
        for block in blocks:
            if (
                not isinstance(block, list)
                or len(block) != 4
                or not all(type(n) is int and n >= 0 for n in block)
                or not block[0]
                or not sum(block[1:])
            ):
                raise ValueError(f"{room_id} 回放分区规格非法")
            spec_blocks.append((block[0], block[1], block[2], block[3]))
        widths = [max(b[i] for b in spec_blocks) for i in (1, 2, 3)]
        if not all(widths):
            raise ValueError(f"{room_id} 回放布局需要三个座区，允许个别排缺区")
        # posId 的末四位按两位排号、两位列号生成，过道也占列。
        if sum(b[0] for b in spec_blocks) > 99 or sum(widths) + 2 > 99:
            raise ValueError(f"{room_id} 回放布局超出两位行列编号范围")
        layouts[room_id] = expand_spec_rows(spec_blocks)
    return layouts


def replay_position_map(layout: dict[str, Any]) -> dict[str, str]:
    """生成回放布局 posId 到分区排座编码的对照映射。

    A 图上从左至右为窗、中、门；B 画面从左至右为门、中、窗，分区内独立计排。

    Args:
        layout: 已通过契约校验的三区两过道布局字典。

    Returns:
        posId 到 `{zone}{row:02d}-{seat:02d}` 的映射字典。

    Raises:
        ValueError: 布局不包含恰好两列纵向过道。
    """
    occupied = {s["col"] for s in layout["seats"]}
    aisles = sorted(set(range(1, layout["gridCols"] + 1)) - occupied)
    if len(aisles) != 2:
        raise ValueError("回放位置对照需要三个座区和两列过道")
    counters: Counter[str] = Counter()
    positions: dict[str, str] = {}
    by_row: dict[tuple[int, str], list[dict[str, Any]]] = {}
    for seat in layout["seats"]:
        col = seat["col"]
        zone = "R" if col < aisles[0] else "M" if col < aisles[1] else "W"
        by_row.setdefault((seat["row"], zone), []).append(seat)
    for (_, zone), seats in sorted(by_row.items()):
        counters[zone] += 1
        for index, seat in enumerate(sorted(seats, key=lambda s: -s["col"]), start=1):
            positions[seat["posId"]] = f"{zone}{counters[zone]:02d}-{index:02d}"
    return positions


def _is_local_replay_endpoint(base_url: str) -> bool:
    """检查回放模式 --apply 的目标地址是否严格为本机回环根地址。"""
    try:
        endpoint = urlsplit(base_url)
        return (
            endpoint.scheme in {"http", "https"}
            and endpoint.hostname in {"127.0.0.1", "::1", "localhost"}
            and endpoint.username is None
            and endpoint.password is None
            and endpoint.port != 0
            and endpoint.path in {"", "/"}
            and not endpoint.query
            and not endpoint.fragment
        )
    except ValueError:
        return False


def generate_three_zone_layout(
    room_id: str,
    capacity: int,
    *,
    replay_rows: list[tuple[int, int, int]] | None = None,
) -> dict[str, Any]:
    """为指定教室生成符合 A-API-16 契约的三区两过道无编号座位布局。

    Args:
        room_id: 教室唯一业务标识（如 B2-B204）。
        capacity: 教务核定座位数或实测座位数。
        replay_rows: 可选的隔离回放逐排三区列数覆盖。

    Returns:
        符合 A-API-16 请求体格式的布局字典。

    Raises:
        ValueError: 座位数非正或生成的布局未通过契约自检。
    """
    if capacity <= 0:
        raise ValueError(f"{room_id} 座位数必须 > 0")

    verified_spec = VERIFIED_ROOM_SPECS.get(room_id)
    if verified_spec is not None:
        physical_capacity = spec_seat_count(verified_spec["rows"])
        use_verified = capacity in (verified_spec["registrarCapacity"], physical_capacity)
    else:
        physical_capacity = 0
        use_verified = False

    if replay_rows is not None:
        row_zones = replay_rows
        expected_capacity = sum(sum(row) for row in row_zones)
        source_mode = "REPLAY"
    elif use_verified and verified_spec is not None:
        row_zones = expand_spec_rows(verified_spec["rows"])
        expected_capacity = physical_capacity
        source_mode = "VERIFIED_ROOM"
    else:
        row_zones = expand_row_zones(capacity)
        expected_capacity = capacity
        source_mode = "VERIFIED_TIER" if capacity in CAMERA_VERIFIED_TIERS else "INFERRED"

    assert sum(left + center + right for left, center, right in row_zones) == expected_capacity, (
        f"排布总座位数与 {expected_capacity} 不一致"
    )

    max_left = max(left for left, _, _ in row_zones)
    max_center = max(center for _, center, _ in row_zones)
    max_right = max(right for _, _, right in row_zones)

    grid_rows = len(row_zones)
    # 两列纵向过道分别位于第 max_left+1 列与第 max_left+max_center+2 列
    grid_cols = max_left + 1 + max_center + 1 + max_right

    room_token = room_id.replace("-", "")
    seats: list[dict[str, Any]] = []

    x_min, x_max = 0.06, 0.94
    y_min, y_max = 0.10, 0.92

    for r_idx, (l_cnt, c_cnt, r_cnt) in enumerate(row_zones, start=1):
        y_ratio = (r_idx - 1) / (grid_rows - 1) if grid_rows > 1 else 0.5
        y_val = round(y_min + y_ratio * (y_max - y_min), 4)

        row_cols: list[int] = []
        # 左区：靠过道对齐，若本排较短则在最左侧留空
        left_start = (max_left - l_cnt) + 1
        row_cols.extend(range(left_start, max_left + 1))
        # 中区：居中对齐（第 max_left + 2 .. max_left + max_center + 1 列）
        center_offset = (max_center - c_cnt) // 2
        center_start = max_left + 2 + center_offset
        row_cols.extend(range(center_start, center_start + c_cnt))
        # 右区：靠过道对齐
        right_start = max_left + max_center + 3
        row_cols.extend(range(right_start, right_start + r_cnt))

        for col_no in row_cols:
            x_ratio = (col_no - 1) / (grid_cols - 1) if grid_cols > 1 else 0.5
            x_val = round(x_min + x_ratio * (x_max - x_min), 4)
            pos_id = f"P-{room_token}-V1-{r_idx:02d}{col_no:02d}"
            seats.append({
                "posId": pos_id,
                "row": r_idx,
                "col": col_no,
                "x": x_val,
                "y": y_val,
                "prevPosId": None,
            })

    if source_mode == "REPLAY":
        change_summary = f"隔离回放布局（{expected_capacity} 座，{grid_rows} 排，教务台账不变）"
    elif source_mode == "VERIFIED_ROOM" and verified_spec is not None:
        change_summary = f"实拍逐室校准布局（{verified_spec['note']}，{grid_rows}排{grid_cols}列）"
    elif source_mode == "VERIFIED_TIER":
        if capacity in SUPPLEMENT_ROW_TIERS:
            change_summary = f"实拍校准档位模板（含补足座对齐教务 {capacity} 座，{grid_rows} 排）"
        else:
            change_summary = f"实拍校准三区两过道基准布局（教务核定 {capacity} 座，{grid_rows} 排）"
    else:
        change_summary = f"三区两过道推断基准布局（教务核定 {capacity} 座，{grid_rows} 排，待实地核验）"

    layout = {
        "baseLayoutVersion": None,
        "gridRows": grid_rows,
        "gridCols": grid_cols,
        "changeSummary": change_summary,
        "seats": seats,
    }
    validate_layout(room_id, expected_capacity, layout)
    return layout


def validate_layout(room_id: str, expected_capacity: int, layout: dict[str, Any]) -> None:
    """校验生成布局的顶层契约字段、容量、行列唯一性与归一化坐标精度。

    Args:
        room_id: 教室业务标识。
        expected_capacity: 期望座位数。
        layout: 待校验的布局字典。

    Raises:
        ValueError: 任一契约约束不满足时抛出。
    """
    if set(layout.keys()) != LAYOUT_CONTRACT_KEYS:
        raise ValueError(f"{room_id} 布局顶层字段不符合契约: {sorted(layout.keys())}")
    summary = layout["changeSummary"]
    if not isinstance(summary, str) or not (1 <= len(summary.strip()) <= 255):
        raise ValueError(f"{room_id} changeSummary 长度非法: {summary!r}")
    grid_rows = layout["gridRows"]
    grid_cols = layout["gridCols"]
    seats = layout["seats"]
    if not (1 <= grid_rows <= 65535 and 1 <= grid_cols <= 65535):
        raise ValueError(f"{room_id} grid 尺寸越界: {grid_rows}x{grid_cols}")
    if len(seats) != expected_capacity:
        raise ValueError(f"{room_id} 座位数不一致: len={len(seats)} != {expected_capacity}")

    seen_pos_ids: set[str] = set()
    seen_coords: set[tuple[int, int]] = set()
    for s in seats:
        pid = s["posId"]
        r, c = s["row"], s["col"]
        if len(pid) > 64 or pid in seen_pos_ids:
            raise ValueError(f"{room_id} posId 非法或重复: {pid}")
        seen_pos_ids.add(pid)
        if not (1 <= r <= grid_rows and 1 <= c <= grid_cols):
            raise ValueError(f"{room_id} 座位坐标越界: ({r}, {c})")
        if (r, c) in seen_coords:
            raise ValueError(f"{room_id} 座位行列重复: ({r}, {c})")
        seen_coords.add((r, c))
        for axis in ("x", "y"):
            dec = Decimal(str(s[axis])).normalize()
            exponent = dec.as_tuple().exponent
            if (
                not isinstance(exponent, int)
                or exponent < -4
                or dec < Decimal("0")
                or dec > Decimal("1")
            ):
                raise ValueError(f"{room_id} {axis} 超出归一化/4位小数契约: {s[axis]}")


def post_json(
    base_url: str,
    path: str,
    token: str,
    idem_key: str,
    payload: dict[str, Any],
) -> tuple[int, str]:
    """向模块 A 接口发送带鉴权与幂等键的 JSON POST 请求。

    Args:
        base_url: 服务基地址。
        path: 接口相对路径。
        token: 管理员 Bearer 令牌。
        idem_key: 幂等键。
        payload: JSON 请求体字典。

    Returns:
        (HTTP 状态码, 响应文本) 元组。
    """
    url = base_url.rstrip("/") + path
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        url=url,
        data=body,
        method="POST",
        headers={
            "Content-Type": "application/json; charset=utf-8",
            "Authorization": f"Bearer {token}",
            "Idempotency-Key": idem_key,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status, resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as err:
        return err.code, err.read().decode("utf-8", errors="replace")


VERIFY_QUERY_DATE = "2026-12-16"
VERIFY_QUERY_SLOTS = ("S1", "1-2", "S3", "3-4")
BUILDING_VERIFIABLE_FIELDS = frozenset({"buildingId", "buildingName", "buildingType"})
ROOM_VERIFIABLE_FIELDS = frozenset({"roomId", "buildingId", "floor", "roomNo", "venueCategory"})


def get_json(base_url: str, path: str, token: str) -> tuple[int, str]:
    """向模块 A 接口发送带鉴权的 GET 请求。

    Args:
        base_url: 服务基地址。
        path: 接口相对路径与查询参数。
        token: 管理员 Bearer 令牌。

    Returns:
        (HTTP 状态码, 响应文本) 元组。
    """
    url = base_url.rstrip("/") + path
    req = urllib.request.Request(
        url=url,
        method="GET",
        headers={"Authorization": f"Bearer {token}"},
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status, resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as err:
        return err.code, err.read().decode("utf-8", errors="replace")


def _response_data(body: str) -> dict[str, Any] | None:
    try:
        payload = json.loads(body)
    except json.JSONDecodeError:
        return None
    if not isinstance(payload, dict) or payload.get("code") != 0:
        return None
    data = payload.get("data")
    return data if isinstance(data, dict) else None


def verify_building_matches(
    base_url: str, token: str, expected: dict[str, Any]
) -> tuple[bool, str]:
    """409 后回读楼栋清单，核对 buildingId 与 IF-A-12 可见的 buildingName/buildingType。

    Args:
        base_url: 服务基地址。
        token: 管理员 Bearer 令牌。
        expected: 期望提交的楼栋字典。

    Returns:
        (是否一致, 说明文本) 元组。
    """
    status, body = get_json(base_url, "/api/v1/resource/buildings?includeDisabled=true", token)
    if status != 200:
        return False, f"回读楼栋清单失败: HTTP {status} {body}"
    data = _response_data(body)
    if data is None:
        return False, f"回读楼栋清单响应非法: {body}"
    items = data.get("items")
    if not isinstance(items, list):
        return False, f"回读楼栋清单缺少 items: {body}"
    matched = [
        it
        for it in items
        if isinstance(it, dict) and it.get("buildingId") == expected["buildingId"]
    ]
    if not matched:
        return False, f"409 冲突但楼栋清单中不存在 buildingId={expected['buildingId']}"
    existing = matched[0]
    mismatches: list[str] = []
    for field in ("buildingName", "buildingType"):
        if existing.get(field) != expected.get(field):
            mismatches.append(f"{field}: 现有={existing.get(field)!r} 期望={expected.get(field)!r}")
    if mismatches:
        return False, "已存在楼栋与期望不一致（" + "；".join(mismatches) + "）"
    return True, "已存在楼栋的 buildingId/buildingName/buildingType 与期望一致"


def verify_room_matches(base_url: str, token: str, expected: dict[str, Any]) -> tuple[bool, str]:
    """409 后通过 IF-A-01 按期望楼栋回读教室台账，核对 roomId/buildingId/floor/roomNo/venueCategory。"""
    building_id = expected["buildingId"]
    room_id = expected["roomId"]
    slot_errors: list[str] = []
    for slot in VERIFY_QUERY_SLOTS:
        page = 1
        found: dict[str, Any] | None = None
        slot_rejected = False
        while page <= 20:
            path = (
                f"/api/v1/resource/rooms?date={VERIFY_QUERY_DATE}&slot={quote(slot)}"
                f"&building={quote(building_id)}&page={page}&pageSize=100"
            )
            status, body = get_json(base_url, path, token)
            if status != 200:
                slot_errors.append(f"slot={slot} HTTP {status} {body}")
                slot_rejected = True
                break
            data = _response_data(body)
            if data is None:
                slot_errors.append(f"slot={slot} 响应非法 {body}")
                slot_rejected = True
                break
            items = data.get("items")
            if not isinstance(items, list):
                slot_errors.append(f"slot={slot} 缺少 items")
                slot_rejected = True
                break
            for it in items:
                if isinstance(it, dict) and it.get("roomId") == room_id:
                    found = it
                    break
            if found is not None:
                break
            total = data.get("total")
            if not isinstance(total, int) or not items or page * 100 >= total:
                break
            page += 1
        if slot_rejected:
            continue
        if found is None:
            return False, f"409 冲突但教室清单(building={building_id})中未找到 roomId={room_id}"
        mismatches: list[str] = []
        for field in ("buildingId", "floor", "roomNo", "venueCategory"):
            if found.get(field) != expected.get(field):
                mismatches.append(f"{field}: 现有={found.get(field)!r} 期望={expected.get(field)!r}")
        if mismatches:
            return False, "已存在教室与期望不一致（" + "；".join(mismatches) + "）"
        return True, "已存在教室的 buildingId/floor/roomNo/venueCategory 与期望一致"
    return False, "无法通过 IF-A-01 回读教室台账: " + " | ".join(slot_errors)


def verify_layout_matches(base_url: str, token: str, room_id: str,
                          expected_layout: dict[str, Any]) -> tuple[bool, str]:
    """409 后回读当前已发布布局，逐项核对网格、容量、posId 集合与坐标是否与期望一致。"""
    status, body = get_json(base_url, f"/api/v1/resource/rooms/{quote(room_id)}/layout", token)
    if status != 200:
        return False, f"回读当前已发布布局失败: HTTP {status} {body}"
    data = _response_data(body)
    if data is None:
        return False, f"回读布局响应非法: {body}"
    if data.get("roomId") != room_id:
        return False, f"回读布局 roomId 不一致: {data.get('roomId')!r} != {room_id!r}"

    mismatches: list[str] = []

    # A-API-15 版本历史可回读 changeSummary 与状态，补齐 IF-A-03 未返回的提交字段
    history_path = f"/api/v1/resource/rooms/{quote(room_id)}/layouts"
    history_status, history_body = get_json(base_url, history_path, token)
    if history_status != 200:
        return False, f"回读布局版本历史失败: HTTP {history_status} {history_body}"
    history_data = _response_data(history_body)
    if history_data is None:
        return False, f"回读布局版本历史响应非法: {history_body}"
    history_items = history_data.get("items")
    if not isinstance(history_items, list):
        return False, f"回读布局版本历史缺少 items: {history_body}"
    layout_version = data.get("layoutVersion")
    history_item: dict[str, Any] | None = None
    for item in history_items:
        if isinstance(item, dict) and item.get("layoutVersion") == layout_version:
            history_item = item
            break
    if history_item is None:
        mismatches.append(f"A-API-15 未找到当前已发布布局版本 layoutVersion={layout_version!r}")
    else:
        if history_item.get("status") != "PUBLISHED":
            mismatches.append(f"status: 现有={history_item.get('status')!r} 期望='PUBLISHED'")
        if history_item.get("changeSummary") != expected_layout.get("changeSummary"):
            mismatches.append(
                f"changeSummary: 现有={history_item.get('changeSummary')!r} "
                f"期望={expected_layout.get('changeSummary')!r}"
            )

    for field in ("gridRows", "gridCols"):
        if data.get(field) != expected_layout.get(field):
            mismatches.append(f"{field}: 现有={data.get(field)!r} 期望={expected_layout.get(field)!r}")
    existing_seats_raw = data.get("seats")
    if not isinstance(existing_seats_raw, list):
        return False, "回读布局缺少 seats"
    expected_seats = expected_layout["seats"]
    if len(existing_seats_raw) != len(expected_seats):
        mismatches.append(f"capacity: 现有={len(existing_seats_raw)} 期望={len(expected_seats)}")

    expected_by_pos = {s["posId"]: s for s in expected_seats}
    existing_by_pos: dict[str, dict[str, Any]] = {}
    for seat in existing_seats_raw:
        if not isinstance(seat, dict) or "posId" not in seat:
            return False, f"回读布局座位项非法: {seat!r}"
        pid = seat["posId"]
        if pid in existing_by_pos:
            mismatches.append(f"现有布局 posId 重复: {pid}")
        existing_by_pos[pid] = seat
    if set(existing_by_pos) != set(expected_by_pos):
        only_existing = sorted(set(existing_by_pos) - set(expected_by_pos))[:5]
        only_expected = sorted(set(expected_by_pos) - set(existing_by_pos))[:5]
        mismatches.append(f"posId 集合不一致: 多出={only_existing} 缺少={only_expected}")
    for pid in sorted(set(existing_by_pos) & set(expected_by_pos)):
        actual = existing_by_pos[pid]
        wanted = expected_by_pos[pid]
        for field in ("row", "col"):
            if actual.get(field) != wanted[field]:
                mismatches.append(f"{pid}.{field}: 现有={actual.get(field)!r} 期望={wanted[field]!r}")
        for axis in ("x", "y"):
            try:
                same_coordinate = Decimal(str(actual.get(axis))) == Decimal(str(wanted[axis]))
            except (InvalidOperation, ValueError):
                same_coordinate = False
            if not same_coordinate:
                mismatches.append(f"{pid}.{axis}: 现有={actual.get(axis)!r} 期望={wanted[axis]!r}")
        if actual.get("prevPosId") != wanted.get("prevPosId"):
            actual_prev = actual.get("prevPosId")
            wanted_prev = wanted.get("prevPosId")
            mismatches.append(f"{pid}.prevPosId: 现有={actual_prev!r} 期望={wanted_prev!r}")
    if mismatches:
        shown = "；".join(mismatches[:8])
        more = f"（另有 {len(mismatches) - 8} 项）" if len(mismatches) > 8 else ""
        return False, "已存在布局与期望不一致: " + shown + more
    return True, "已存在布局的容量/网格/posId/坐标/changeSummary 与期望一致"


def main() -> int:
    """命令行入口：支持 --dry-run、--export-samples 与 --apply 模式。

    Returns:
        进程退出码（0 表示成功）。
    """
    parser = argparse.ArgumentParser(description="矿大南湖校区教室台账与三区两过道布局初始化工具")
    parser.add_argument(
        "--data",
        default=str(Path(__file__).resolve().parent / "cumt_nanhu_rooms.json"),
        help="台账数据 JSON 路径",
    )
    parser.add_argument("--dry-run", action="store_true", help="仅本地生成并校验布局，不调用接口")
    parser.add_argument("--export-samples", default="", help="导出典型规格样例 JSON 到指定目录")
    parser.add_argument(
        "--apply",
        action="store_true",
        help="调用模块 A 接口写入服务数据库（需设 RESOURCE_ADMIN_TOKEN）",
    )
    parser.add_argument(
        "--base-url",
        default=os.environ.get("BASE_URL", "http://127.0.0.1:8081"),
        help="resource-service 地址",
    )
    parser.add_argument(
        "--rooms",
        default="",
        help="仅初始化指定 roomId 列表（逗号分隔），默认全部；教学楼仅写入这些教室所属楼栋，宿舍/食堂等非教学楼默认一并写入",
    )
    parser.add_argument(
        "--only-room-buildings",
        action="store_true",
        help="配合 --rooms 使用，仅写入所选教室所属教学楼，跳过宿舍/食堂等非教学楼",
    )
    parser.add_argument(
        "--replay-layouts",
        type=Path,
        help="独立回放库的逐室分区 JSON，默认处理文件内教室；显式 --rooms 中的其他教室沿用原布局",
    )
    args = parser.parse_args()
    if args.only_room_buildings and not args.rooms.strip():
        print("错误: --only-room-buildings 必须与 --rooms 同时使用。", file=sys.stderr)
        return 2
    try:
        replay = load_replay_layouts(args.replay_layouts) if args.replay_layouts else {}
    except (OSError, ValueError) as exc:
        print(f"回放布局读取失败: {exc}", file=sys.stderr)
        return 2
    if replay and args.apply and not args.dry_run and not _is_local_replay_endpoint(args.base_url):
        print("回放布局仅允许向本机隔离测试服务初始化", file=sys.stderr)
        return 2

    with open(args.data, "r", encoding="utf-8") as f:
        dataset = json.load(f)

    buildings = dataset["buildings"]
    classrooms = dataset["classrooms"]
    target_rooms = {r.strip() for r in args.rooms.split(",") if r.strip()} if args.rooms else None
    if replay:
        eligible = {
            r["roomId"] for r in classrooms if r.get("hasLayout") and r["academicSeatCount"] > 0
        }
        if not replay.keys() <= eligible:
            print("回放布局包含台账外或没有布局的教室", file=sys.stderr)
            return 2
        if target_rooms is None:
            target_rooms = set(replay)
        elif not (target_rooms & replay.keys()):
            print("--rooms 未选中任何回放教室", file=sys.stderr)
            return 2
    if target_rooms is not None:
        known_room_ids = {room["roomId"] for room in classrooms}
        unknown_rooms = sorted(target_rooms - known_room_ids)
        if unknown_rooms:
            print("错误: --rooms 包含台账中不存在的 roomId: " + ", ".join(unknown_rooms), file=sys.stderr)
            return 2
    if target_rooms is None:
        target_buildings = buildings
    else:
        needed_building_ids = {
            room["buildingId"] for room in classrooms if room["roomId"] in target_rooms
        }
        target_buildings = [
            b
            for b in buildings
            if b["buildingId"] in needed_building_ids
            or (
                not args.only_room_buildings
                and b.get("buildingType") in NON_TEACHING_BUILDING_TYPES
            )
        ]

    generated: dict[str, dict[str, Any]] = {}
    tier_counter: Counter[int] = Counter()
    verified_room_count = 0
    verified_tier_room_count = 0
    inferred_room_count = 0
    for room in classrooms:
        rid = room["roomId"]
        if target_rooms is not None and rid not in target_rooms:
            continue
        if room.get("hasLayout", False) and room["academicSeatCount"] > 0:
            cap = room["academicSeatCount"]
            layout = generate_three_zone_layout(rid, cap, replay_rows=replay.get(rid))
            generated[rid] = layout
            if rid in replay:
                continue
            tier_counter[cap] += 1
            if rid in VERIFIED_ROOM_SPECS and cap in (
                VERIFIED_ROOM_SPECS[rid]["registrarCapacity"],
                spec_seat_count(VERIFIED_ROOM_SPECS[rid]["rows"]),
            ):
                verified_room_count += 1
                verified_tier_room_count += 1
            elif cap in CAMERA_VERIFIED_TIERS:
                verified_tier_room_count += 1
            else:
                inferred_room_count += 1

    total_gen = len(generated)
    if replay:
        print(f"回放布局 {len(replay.keys() & generated.keys())} 间，未计入实拍校准数量")
    coverage_pct = (verified_tier_room_count * 100.0 / total_gen) if total_gen else 0.0
    print(f"楼栋总数: {len(buildings)} | 实体教室总数: {len(classrooms)} | 已生成并通过自检的布局数: {total_gen}")
    print(
        f"实拍覆盖统计: 逐室校准 {verified_room_count} 间（其中 B3-B102 待独立复核） | "
        f"实拍校准档位覆盖 {verified_tier_room_count}/{total_gen} 间（{coverage_pct:.1f}%） | "
        f"未拍摄推断 {inferred_room_count} 间"
    )
    print("教务座位数规格分布:", dict(sorted(tier_counter.items())))

    if args.export_samples:
        sample_dir = Path(args.export_samples)
        sample_dir.mkdir(parents=True, exist_ok=True)
        samples = [
            ("B5-B105", "B5-B105_60_verified.json"),
            ("B4-C401", "B4-C401_70_verified.json"),
            ("B4-C104", "B4-C104_70_verified.json"),
            ("B2-B204", "B2-B204_110_verified.json"),
            ("B2-A302", "B2-A302_110_verified.json"),
            ("B3-A103", "B3-A103_137_verified.json"),
            ("B3-B102", "B3-B102_137_verified.json"),
            ("B4-A501", "B4-A501_141_verified.json"),
            ("B1-A301", "B1-A301_170_verified.json"),
            ("B2-C201", "B2-C201_211_verified.json"),
            ("B2-C302", "B2-C302_300.json"),
        ]
        for rid in sorted(generated.keys() & replay.keys()):
            item = generated[rid]
            name = quote(rid, safe="")
            for suffix, payload in (("layout", item), ("positions", replay_position_map(item))):
                out_text = json.dumps(payload, ensure_ascii=False, indent=2) + "\n"
                (sample_dir / f"{name}_replay_{suffix}.json").write_text(
                    out_text, encoding="utf-8"
                )
            print(f"导出回放布局和位置对照: {rid}，{len(item['seats'])} 座")
        for rid, filename in samples:
            if rid in generated and rid not in replay:
                out_path = sample_dir / filename
                payload = {"roomId": rid, **generated[rid]}
                out_text = json.dumps(payload, ensure_ascii=False, indent=2) + "\n"
                out_path.write_text(out_text, encoding="utf-8")
                print(f"导出样例: {out_path}")

    if args.apply and not args.dry_run:
        token = os.environ.get("RESOURCE_ADMIN_TOKEN", "").strip()
        if not token:
            print("错误: 使用 --apply 时必须通过环境变量 RESOURCE_ADMIN_TOKEN 提供管理员令牌。", file=sys.stderr)
            return 2

        for b in target_buildings:
            status, body = post_json(
                args.base_url,
                "/api/v1/resource/buildings",
                token,
                f"seed-bldg-{b['buildingId']}",
                b,
            )
            if status == 200:
                continue
            if status == 409:
                ok, reason = verify_building_matches(args.base_url, token, b)
                if not ok:
                    print(f"创建楼栋冲突且未能确认与期望一致 {b['buildingId']}: {reason}", file=sys.stderr)
                    return 1
                unverified_building_fields = sorted(set(b) - BUILDING_VERIFIABLE_FIELDS)
                if unverified_building_fields:
                    print(
                        f"创建楼栋冲突：回读 IF-A-12 已核对 buildingId/buildingName/buildingType 一致，"
                        f"但现有接口无法核实字段 {unverified_building_fields}（campus/academicBuildingCode 等）；"
                        f"无法确认改动是否已生效，停止后续写入，请人工核对 {b['buildingId']}。",
                        file=sys.stderr,
                    )
                    return 1
                print(f"楼栋 {b['buildingId']} 已存在，409 已核验全部提交字段一致，跳过: {reason}")
                continue
            print(f"创建楼栋失败 {b['buildingId']}: HTTP {status} {body}", file=sys.stderr)
            return 1

        for room in classrooms:
            rid = room["roomId"]
            if target_rooms is not None and rid not in target_rooms:
                continue
            room_req = {
                "roomId": rid,
                "buildingId": room["buildingId"],
                "floor": room["floor"],
                "roomNo": room["roomNo"],
                "academicVenueName": room["academicVenueName"],
                "venueCategory": room["venueCategory"],
            }
            status, body = post_json(
                args.base_url,
                "/api/v1/resource/rooms",
                token,
                f"seed-room-{rid}",
                room_req,
            )
            if status not in (200, 409):
                print(f"创建教室失败 {rid}: HTTP {status} {body}", file=sys.stderr)
                return 1
            if status == 409:
                ok, reason = verify_room_matches(args.base_url, token, room_req)
                if not ok:
                    print(f"创建教室冲突且未能确认与期望一致 {rid}: {reason}", file=sys.stderr)
                    return 1
                unverified_room_fields = sorted(set(room_req) - ROOM_VERIFIABLE_FIELDS)
                if unverified_room_fields:
                    print(
                        f"创建教室冲突：回读 IF-A-01 已核对 roomId/buildingId/floor/roomNo/venueCategory 一致，"
                        f"但现有接口无法核实字段 {unverified_room_fields}（academicVenueName）；"
                        f"无法确认改动是否已生效，停止教室 {rid} 的后续布局发布，请人工核对。",
                        file=sys.stderr,
                    )
                    return 1
                print(f"教室 {rid} 已存在，409 已核验全部提交字段一致，继续核验/发布布局: {reason}")
            if rid in generated:
                l_status, l_body = post_json(
                    args.base_url,
                    f"/api/v1/resource/rooms/{rid}/layouts",
                    token,
                    f"seed-replay-layout-{rid}-v1" if rid in replay else f"seed-layout-{rid}-v1",
                    generated[rid],
                )
                if l_status == 409:
                    ok, reason = verify_layout_matches(args.base_url, token, rid, generated[rid])
                    if not ok:
                        print(f"发布布局冲突且未能确认与期望一致 {rid}: {reason}", file=sys.stderr)
                        return 1
                    print(f"教室 {rid} 布局已存在，409 已核验一致，跳过: {reason}")
                elif l_status != 200:
                    print(f"发布布局失败 {rid}: HTTP {l_status} {l_body}", file=sys.stderr)
                    return 1
        print("初始化写入完成（200 新建或幂等重放 / 409 全部提交字段已回读核验一致后跳过）。")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
