"""不依赖 MySQL 的观测及发布精度回归。"""

from datetime import UTC, datetime, timedelta, timezone
from unittest.mock import Mock

import pytest

from monitor.domain import Observation, Sample, Seat
from monitor.provenance import save_observations
from monitor.publishing import enqueue, stamp


@pytest.mark.parametrize(
    ("micros", "expected_ms"), [(123000, 123), (123499, 123), (123800, 123), (999999, 999)]
)
def test_frame_and_event_share_utc_milliseconds(micros, expected_ms):
    now = datetime(2026, 12, 22, 7, 59, 59, micros, tzinfo=timezone(timedelta(hours=8)))
    captured = now - timedelta(seconds=30)
    sample = Sample(0, 0, captured, 0, {"p": Observation(False, False)})
    cur = Mock(rowcount=1, lastrowid=1)
    save_observations(cur, 1, sample, {"p": Seat("AVAILABLE", True)}, now)
    (row,) = cur.executemany.call_args.args[1]
    body = dict(roomId="R", cameraId="C", captureTime=stamp(captured), publishTime=stamp(now))
    event = enqueue(cur, 1, "STATE_PUBLISHED", now, body, number=0, seq=0)
    stored_event_time = cur.execute.call_args_list[0].args[1][3]
    expected = datetime(2026, 12, 21, 23, 59, 59, expected_ms * 1000)
    assert row[5] == expected - timedelta(seconds=30)  # capture_time 紧接 media_ms
    assert row[-2] == row[-1] == stored_event_time == expected
    assert event["occurredAt"] == body["publishTime"] == f"2026-12-21T23:59:59.{expected_ms:03d}Z"


def test_reject_clock_reversal_even_within_one_millisecond():
    captured = datetime(2026, 12, 21, microsecond=123800, tzinfo=UTC)
    sample = Sample(0, 0, captured, 0, {"p": Observation(False, False)})
    with pytest.raises(ValueError, match="采集或发布时间无效"):
        save_observations(
            Mock(), 1, sample, {"p": Seat("AVAILABLE", True)}, captured - timedelta(microseconds=1)
        )
