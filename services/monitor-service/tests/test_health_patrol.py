from datetime import UTC, datetime, timedelta

import pytest

from monitor.health import health_item
from monitor.interruptions import SessionGuard

NOW = datetime(2026, 12, 28, 2, tzinfo=UTC)


def item(**overrides):
    row = dict(
        room_id="room",
        camera_id="camera",
        status="RUNNING",
        started_at=NOW,
        ended_at=None,
        observed=None,
        last_valid=None,
        occurred_at=None,
        recovered_at=None,
        event_type=None,
        media_ref="secret",
        pos_id="seat",
    )
    return health_item(row | overrides, NOW)


def test_timeout_and_minimum_fields():
    boundary = NOW - timedelta(seconds=90)
    assert item(started_at=None)["status"] == "IDLE"
    assert item(started_at=boundary)["status"] == "STARTING"
    assert item(started_at=boundary, observed=boundary)["status"] == "OK"
    late = item(started_at=boundary - timedelta(milliseconds=1))
    assert late["status"] == "STALE"
    assert late["occurredAt"] == late["updatedAt"] == "2026-12-28T01:59:59.999Z"
    assert late["lastValidAt"] is None
    assert set(late) == {
        "roomId",
        "cameraId",
        "status",
        "reason",
        "lastObservationAt",
        "lastValidAt",
        "occurredAt",
        "recoveredAt",
        "updatedAt",
    }


@pytest.mark.parametrize("reason", ["STREAM_LOST", "INFERENCE_FAILED", "STALE", "PAUSED"])
def test_active_fault_recovery_and_fresh_frame(reason):
    old = NOW - timedelta(minutes=5)
    row = dict(started_at=old, observed=old, last_valid=old, event_type=reason, occurred_at=old)
    assert item(**row)["status"] == reason
    recovered = item(**row, recovered_at=NOW)
    assert recovered["status"] == "RECOVERED"
    assert recovered["reason"] == reason
    assert recovered["lastValidAt"] != recovered["recoveredAt"]
    assert item(**(row | dict(recovered_at=NOW, observed=NOW)))["status"] == "OK"
    assert item(**row, ended_at=NOW)["status"] == "IDLE"


def test_mysql_health_roundtrip():
    from test_interruptions import isolated_db, open_session

    from monitor.domain import Observation, Sample
    from monitor.health import _QUERY

    db = isolated_db()
    rooms = tuple(f"patrol-{n}" for n in range(10))
    sessions = [open_session(db, room, "cam-" + room) for room in rooms]
    now = datetime.now(UTC).replace(microsecond=0)
    guard = SessionGuard(db, sessions[0], ("p",), now)

    def read():
        with db.transaction() as cur:
            cur.execute(_QUERY, (rooms,))
            rows = cur.fetchall()
        assert len(rows) == 10
        return health_item(rows[0], now + timedelta(seconds=10))

    def publish(n):
        at = now + timedelta(seconds=n)
        assert guard.publish(Sample(n, n * 25, at, n * 1000, {"p": Observation(True, False)}), at)

    publish(0)
    publish(1)
    assert read()["status"] == "OK"
    assert guard.interrupt("STREAM_LOST", now + timedelta(seconds=2))
    failure = read()
    assert failure["status"] == "STREAM_LOST" and failure["lastValidAt"]
    assert read() == failure
    assert guard.recover(now + timedelta(seconds=3))
    assert read()["status"] == "RECOVERED"
    publish(4)
    assert read()["status"] == "OK"
    assert guard.interrupt("INFERENCE_FAILED", now + timedelta(seconds=5))
    assert read()["status"] == "INFERENCE_FAILED"
    with db.transaction() as cur:
        cur.execute(
            "UPDATE monitoring_task SET source='REPLAY',media_ref='hidden' WHERE room_id=%s", (rooms[0],)
        )
    assert read()["status"] == "IDLE"
