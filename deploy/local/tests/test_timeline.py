"""Checks for subscribers joining after the detector has already confirmed a seat."""

import sys
import unittest
from datetime import UTC, datetime, timedelta
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

ROOT = Path(__file__).resolve().parents[3]
sys.path[:0] = [str(ROOT / "deploy/local"), str(ROOT / "services/monitor-service")]
import run

try:
    from timeline import SnapshotGuard, decode_snapshot
except ModuleNotFoundError as exc:
    # The launcher-only CI job installs the Python standard library alone.
    if exc.name not in {"httpx", "pydantic", "pymysql"}:
        raise
    decode_snapshot = None


class GatewayPreflight(unittest.TestCase):
    def check(self, health, *, broken=False):
        adapter = MagicMock()
        provider = adapter.Vision.return_value
        provider.ask.return_value = health
        if broken:
            provider.ask.side_effect = OSError("test disconnect")
        before = sys.path[:]
        try:
            with patch.dict(sys.modules, {"vision_link": adapter}):
                run.cloud_health()
        finally:
            self.assertEqual(sys.path, before)
            provider.ask.assert_called_once_with("health")
            provider.close.assert_called_once()

    def test_waits_for_shared_gateway_without_demanding_an_archive(self):
        self.check({"timeline": 1, "archive_ready": False})

    def test_rejects_legacy_and_offline_gateway(self):
        self.assertRaises(RuntimeError, self.check, {"clips": 10})
        self.assertRaises(RuntimeError, self.check, {}, broken=True)


@unittest.skipIf(
    decode_snapshot is None,
    "install monitor-service/requirements-replay.txt for B integration",
)
class SharedSnapshots(unittest.TestCase):
    def setUp(self):
        self.now = datetime.now(UTC)
        self.epoch = "a" * 32
        self.manifest = SimpleNamespace(
            media={f"R{i}": SimpleNamespace(positions={"P1": "a"}) for i in range(10)},
            modelVersion="test",
        )
        self.data = {"id": self.epoch + ":7", "n": 7, "rooms": {}}
        for r in self.manifest.media:
            self.data["rooms"][r] = dict(
                sample=dict(
                    ref=r,
                    n=7,
                    seq=1890,
                    media=210000,
                    captured=(self.now - timedelta(seconds=12)).isoformat(),
                    preview="f" * 64,
                    model="test",
                    elapsed=22,
                    rows={"P1": [True, False, 0.87, None]},
                ),
                seats={"P1": ["OCCUPIED", True, None]},
            )

    def decode(self, after=""):
        return decode_snapshot(self.data, self.manifest, after, self.now)

    def test_join_at_7_and_publish_the_confirmed_classification_only_once(self):
        key, frames = self.decode()
        self.assertEqual(key, self.data["id"])
        self.assertEqual(len(frames), 10)
        sample, _, seats = frames["R0"]
        self.assertEqual(seats["P1"].state, "OCCUPIED")
        guard = SnapshotGuard(None, 5, ["P1"], sample.capture_time)
        with patch("timeline.record_frame", return_value={"eventId": "t"}) as write:
            self.assertIsNotNone(guard.publish_snapshot(sample, seats, self.now))
            self.assertIsNone(guard.publish_snapshot(sample, seats, self.now))
            write.assert_called_once()

    def test_unchanged_late_join_and_restarted_gateway(self):
        key, _ = self.decode()
        self.assertIsNone(
            decode_snapshot({"unchanged": key}, self.manifest, key, self.now)
        )
        self.assertIsNone(
            decode_snapshot({"pending": True}, self.manifest, "", self.now)
        )
        self.assertRaises(ValueError, self.decode, key)
        self.assertRaises(ValueError, self.decode, self.epoch + ":8")
        self.assertTrue(self.decode("b" * 32 + ":20"))

    def test_drop_incomplete_stale_or_inconsistent_batch(self):
        self.now += timedelta(seconds=82)
        self.assertRaises(ValueError, self.decode)
        self.now -= timedelta(seconds=82)
        first = self.data["rooms"]["R0"]
        first["seats"]["P1"] = ["AVAILABLE", True, None]
        self.assertRaises(ValueError, self.decode)
        first["seats"]["P1"] = ["OCCUPIED", True, None]
        self.data["rooms"].pop("R9")
        self.assertRaises(ValueError, self.decode)

    def test_clock_lead_defers_the_whole_batch_without_advancing_or_changing_capture(
        self,
    ):
        after = self.epoch + ":6"
        at = self.now + timedelta(milliseconds=127)
        self.data["rooms"]["R9"]["sample"]["captured"] = at.isoformat()
        self.assertIsNone(self.decode(after))
        self.now += timedelta(seconds=1)
        key, frames = self.decode(after)
        self.assertEqual(key, self.epoch + ":7")
        self.assertEqual(frames["R9"][0].capture_time, at)
        self.assertEqual(len(frames), 10)

    def test_large_clock_lead_is_rejected(self):
        at = self.now + timedelta(seconds=3)
        self.data["rooms"]["R9"]["sample"]["captured"] = at.isoformat()
        self.assertRaises(ValueError, self.decode)

    def test_replay_and_raw_images_rejected(self):
        first = self.data["rooms"]["R0"]
        first["sample"]["image"] = "video"
        self.assertRaises(ValueError, self.decode)
        first["sample"].pop("image")
        first["sample"]["n"] = 6
        self.assertRaises(ValueError, self.decode)
