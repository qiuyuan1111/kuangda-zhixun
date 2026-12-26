"""Validated read-only access to the B server's shared ten-room generations."""

import re
from datetime import UTC, datetime, timedelta

from monitor.domain import Observation, Seat, classify
from monitor.interruptions import SessionGuard, expired
from monitor.publishing import record_frame
from monitor.remote import RemoteVision, validate_infer

_ID = re.compile(r"([0-9a-f]{32}):([0-9]{1,18})")
MAX_CLOCK_LEAD = timedelta(seconds=2)


def decode_snapshot(payload, manifest, after, now):
    if payload == {"pending": True}:
        if after:
            raise ValueError("采样服务正在重新启动")
        return None
    if after and payload == {"unchanged": after}:
        return None
    if type(payload) is not dict or set(payload) != {"id", "n", "rooms"}:
        raise ValueError("缺少完整的共享采样批次")
    key, n, rooms = payload["id"], payload["n"], payload["rooms"]
    token = _ID.fullmatch(key) if type(key) is str else None
    if not token or type(n) is not int or int(token[2]) % 20 != n:
        raise ValueError("采样序号与批次不符")
    last = _ID.fullmatch(after)
    if last and last[1] == token[1] and int(token[2]) <= int(last[2]):
        raise ValueError("拒绝重复或乱序的共享采样")
    if type(rooms) is not dict or len(rooms) != 10 or set(rooms) != set(manifest.media):
        raise ValueError("共享采样未覆盖完整的十路绑定")
    batch = {}
    pending_clock = False
    for ref, entry in rooms.items():
        if type(entry) is not dict or set(entry) != {"sample", "seats"}:
            raise ValueError("共享采样字段不符")
        sample, diag = validate_infer(
            entry["sample"],
            ref=ref,
            n=n,
            binding=manifest.media[ref],
            manifest=manifest,
        )
        if sample.capture_time - now > MAX_CLOCK_LEAD or expired(
            sample.capture_time, now
        ):
            raise ValueError("拒绝过期或未来的共享采样")
        # A warm batch can arrive before the subscriber clock reaches the final capture.
        # Keep the old cursor and re-read on the next poll. Never publish a future frame.
        if sample.capture_time > now:
            pending_clock = True
        states = entry["seats"]
        if type(states) is not dict or set(states) != set(sample.observations):
            raise ValueError("共享座位与检测结果不符")
        seats = {}
        for pos, row in states.items():
            if type(row) is not list or len(row) != 3 or type(row[1]) is not bool:
                raise ValueError("共享座位格式错误")
            # An occupied result requires the server's preceding frame. A late subscriber
            # must use that decision instead of restarting its own two-sample counter.
            seat = Seat(*row)
            detection = sample.observations[pos]
            if seat != classify(detection, None, False) and (
                not n or seat != classify(detection, Observation(True, None), False)
            ):
                raise ValueError("座位判定与原始观测不一致")
            seats[pos] = seat
        batch[ref] = (sample, diag, seats)
    return None if pending_clock else (key, batch)


class SharedRemote(RemoteVision):
    def latest(self, after):
        with self._lock:
            payload = self._exchange({"op": "infer", "mode": "latest", "after": after})
            return decode_snapshot(payload, self.manifest, after, datetime.now(UTC))

    def archived(self, ref, n):
        if ref not in self.manifest.media or type(n) is not int or not 0 <= n < 20:
            raise ValueError("无效的回放采样点")
        with self._lock:
            if not self._healthy:
                self.health()
            payload = self._exchange(
                {"op": "infer", "mode": "archive", "ref": ref, "n": n}
            )
            return validate_infer(
                payload,
                ref=ref,
                n=n,
                binding=self.manifest.media[ref],
                manifest=self.manifest,
            )


class SnapshotGuard(SessionGuard):
    """Import verified SIMULATED frames only. Keep server capture times and invalidation rules."""

    def publish_snapshot(self, sample, seats, now):
        with self.lock:
            at = sample.capture_time
            if self.fault or not self.since <= at <= now or expired(at, now):
                return None
            if self.last and (
                sample.number <= self.last.number
                or sample.frame_seq <= self.last.frame_seq
                or at <= self.last.capture_time
                or sample.media_ms <= self.last.media_ms
            ):
                return None
            event = record_frame(
                self.db,
                self.session,
                sample,
                seats,
                self.sequence.positions,
                clock=lambda: now,
            )
            if event:
                self.last = sample
            return event
