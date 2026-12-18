"""B 的逐座核对。推荐限制由 C 结合 E 另行计算，统计结果不写进 BFrame。"""

from collections.abc import Iterable, Mapping

STATES = ("AVAILABLE", "OCCUPIED", "RESERVED_BY_ITEM", "UNKNOWN")


def count_states(
    frame: Mapping, room_id: str, layout_version: int, positions: Iterable[str]
) -> dict[str, int]:
    """按指定布局计数，拒绝重复位置、不完整帧和不同版本的混合输入。"""
    if (
        frame["roomId"] != room_id
        or type(frame["layoutVersion"]) is not int
        or frame["layoutVersion"] != layout_version
    ):
        raise ValueError("教室或布局版本不一致")
    expected = tuple(positions)
    remaining = set(expected)
    if not remaining or len(remaining) != len(expected):
        raise ValueError("布局为空或位置重复")
    counts = dict.fromkeys(STATES, 0)
    for seat in frame["seats"]:
        pos, state, valid = seat["posId"], seat["state"], seat["valid"]
        if pos not in remaining or state not in counts or type(valid) is not bool:
            raise ValueError("位置重复、未登记或观测格式错误")
        remaining.remove(pos)
        counts[state if valid else "UNKNOWN"] += 1
    if remaining:
        raise ValueError("缺失位置，不能按空座统计")
    return counts
