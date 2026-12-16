"""测试媒体及逐座观测规则。时序只在同一任务、会话和布局内有效。"""

from dataclasses import dataclass
from datetime import date, datetime
from typing import Literal


class Fault(Exception):
    def __init__(self, code: int):
        self.code = code
        super().__init__(code)


@dataclass(frozen=True)
class Task:
    room_id: str
    date: date
    slot: str
    layout_version: int
    input_kind: Literal["PHOTO", "VIDEO", "SEQUENCE"]
    source: Literal["SIMULATED", "REPLAY"]
    media_ref: str
    camera_id: str | None = None


@dataclass(frozen=True)
class Observation:
    person: bool | None
    item: bool | None
    # 遮挡、推理失败或映射不确定时由检测端给出原因。
    reason: str | None = None


@dataclass(frozen=True)
class Sample:
    number: int
    frame_seq: int
    capture_time: datetime
    media_ms: int | None
    observations: dict[str, Observation]


@dataclass(frozen=True)
class Seat:
    state: str
    valid: bool
    reason: str | None = None

    def as_payload(self, pos_id: str) -> dict:
        return {"posId": pos_id, "state": self.state, "valid": self.valid}


def classify(current: Observation | None, previous: Observation | None, photo: bool) -> Seat:
    if current is None:
        return Seat("UNKNOWN", False, "MISSING")
    if current.reason or current.person is None:
        return Seat("UNKNOWN", False, current.reason or "UNCERTAIN")
    if current.person:
        if photo or (previous and previous.person and not previous.reason):
            return Seat("OCCUPIED", True)
        return Seat("UNKNOWN", True, "AWAIT_CONFIRMATION")
    if current.item is None:
        return Seat("UNKNOWN", False, "UNCERTAIN")
    return Seat("RESERVED_BY_ITEM" if current.item else "AVAILABLE", True)


class SeatSequence:
    """每次启动会话或切换布局都新建实例。重复或乱序帧不构成第二次采样。"""

    def __init__(self, positions: tuple[str, ...], photo: bool):
        self.positions = positions
        self.photo = photo
        self.previous: Sample | None = None

    def accept(self, sample: Sample) -> dict[str, Seat] | None:
        last = self.previous
        if last and (
            self.photo
            or sample.number <= last.number
            or sample.frame_seq <= last.frame_seq
            or sample.capture_time <= last.capture_time
            or (
                sample.media_ms is not None
                and last.media_ms is not None
                and sample.media_ms <= last.media_ms
            )
        ):
            return None
        adjacent = last is not None and sample.number == last.number + 1
        if adjacent and last.media_ms is not None and sample.media_ms is not None:
            # 取每个 30 秒周期内第一帧，实际呈现时间可能比目标点晚几十毫秒。
            adjacent = sample.media_ms // 30_000 == last.media_ms // 30_000 + 1
        prior = last.observations if adjacent else {}
        result = {
            pos: classify(sample.observations.get(pos), prior.get(pos), self.photo)
            for pos in self.positions
        }
        self.previous = sample
        return result
