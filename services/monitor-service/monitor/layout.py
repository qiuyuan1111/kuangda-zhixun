"""IF-A-03/04。迁移摄像机标定的对应关系，不复制状态或时间戳。"""

from collections import Counter
from datetime import UTC, datetime
from uuid import UUID


def index(layout):
    """接收已经通过 IF-A-03 单字段校验的 data，核对跨字段约束。"""
    seats = layout["seats"]
    if not seats or len(seats) != layout["capacity"]:
        raise ValueError("座位和容量不符")
    cells = set()
    positions = {}
    for seat in seats:
        pos = seat["posId"]
        row, col = seat["row"], seat["col"]
        if (
            not pos
            or pos in positions
            or (row, col) in cells
            or not 1 <= row <= layout["gridRows"]
            or not 1 <= col <= layout["gridCols"]
        ):
            raise ValueError("位置重复或超出布局")
        cells.add((row, col))
        positions[pos] = seat
    return positions


def remap(before, after):
    """新 posId → 上一版 posId。None 必须重新标定，禁止按数组顺序推断。"""
    old, new = index(before), index(after)
    delta = after["layoutVersion"] - before["layoutVersion"]
    if delta <= 0 or before["roomId"] != after["roomId"]:
        raise ValueError("非同室向前换版")
    result = dict.fromkeys(new)
    if delta != 1:
        return result
    for pos, seat in new.items():
        prev = seat.get("prevPosId")
        if prev is not None:
            if prev in old:
                result[pos] = prev
        elif pos in old and all(old[pos][key] == seat[key] for key in ("row", "col", "x", "y")):
            result[pos] = pos
    refs = Counter(result.values())
    return {key: prev if refs[prev] == 1 else None for key, prev in result.items()}


def observations(mapping, detections):
    """输入为当前帧按原标定位置得到的观测，缺失的键由四态规则判 UNKNOWN。"""
    return {
        key: detections[prev] for key, prev in mapping.items() if prev is not None and prev in detections
    }


def consume_layout(db, event, active):
    """上层先校验 AsyncAPI 消息并从 A 获取当前布局，提交后方可确认消费。"""
    from pymysql.err import IntegrityError

    room = event["payload"]["roomId"]
    version = event["payload"]["layoutVersion"]
    if (
        event["eventType"] != "layout.changed"
        or event["sourceModule"] != "A"
        or event["schemaVersion"] != 1
        or event["aggregateKey"] != room
        or event["aggregateVersion"] != version
        or active["roomId"] != room
        or version < 1
    ):
        raise ValueError("布局事件不一致")
    if active["layoutVersion"] > version:
        return False
    if active["layoutVersion"] < version:
        raise ValueError("等待 A 发布对应布局")
    index(active)
    when = datetime.fromisoformat(event["occurredAt"])
    if when.tzinfo is None:
        raise ValueError("需要带时区的发生时刻")
    event_id = str(UUID(event["eventId"]))
    with db.transaction() as cur:
        try:
            cur.execute(
                """INSERT INTO inbox_event
             (event_id,event_type,source_service,business_key,business_version,occurred_at)
             VALUES (%s,'layout.changed','A',%s,%s,%s)""",
                (event_id, room, str(version), when.astimezone(UTC).replace(tzinfo=None)),
            )
        except IntegrityError as exc:
            if exc.args[0] != 1062:
                raise
            cur.execute(
                """SELECT business_key,business_version,event_type FROM inbox_event
                           WHERE event_id=%s FOR SHARE""",
                (event_id,),
            )
            prior = cur.fetchone()
            if prior and (prior["business_key"], prior["business_version"], prior["event_type"]) != (
                room,
                str(version),
                "layout.changed",
            ):
                raise ValueError("重复事件标识内容冲突") from exc
            return False
        cur.execute(
            """UPDATE monitoring_task SET status='STOPPED' WHERE room_id=%s AND layout_version<%s
                        AND status IN ('PENDING','RUNNING')""",
            (room, version),
        )
        cur.execute(
            """UPDATE monitoring_session s JOIN monitoring_task t USING(task_id)
                    SET s.ended_at=GREATEST(s.started_at,UTC_TIMESTAMP(3))
                    WHERE t.room_id=%s AND t.layout_version<%s AND s.ended_at IS NULL""",
            (room, version),
        )
        cur.execute(
            """UPDATE seat_current_state SET invalidated_at=UTC_TIMESTAMP(3)
                    WHERE room_id=%s AND layout_version<%s AND invalidated_at IS NULL""",
            (room, version),
        )
    return True
