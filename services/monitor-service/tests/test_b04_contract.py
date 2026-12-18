"""TC-B-006。以冻结 Kafka 示例为基础，在同一位置上连续观察物品。"""

import json
from datetime import datetime, timedelta
from pathlib import Path

import jsonschema
import pytest

ROOT = Path(__file__).resolve().parents[3] / "contracts/asyncapi"


def stream():
    event = json.loads((ROOT / "examples/seat_state_published.json").read_text(encoding="utf-8-sig"))
    payload = event["payload"]
    for n in range(61):
        positions = [
            {"posId": p, "state": state, "valid": valid}
            for p, state, valid in (
                ("desk", "RESERVED_BY_ITEM", True),
                ("empty", "AVAILABLE", True),
                ("maybe", "UNKNOWN", True),
                ("missing", "UNKNOWN", False),
            )
        ]
        times = {
            k: (datetime.fromisoformat(payload[k]) + timedelta(seconds=n * 30)).isoformat()
            for k in ("captureTime", "publishTime")
        }
        yield {**payload, **times, "seats": positions}


def test_event_scope_no_recommendation_fields():
    schema = json.loads((ROOT / "schemas/seat_state_published.json").read_text(encoding="utf-8-sig"))
    validator = jsonschema.Draft7Validator(schema["properties"]["payload"])
    for frame in stream():
        validator.validate(frame)
        assert [s["posId"] for s in frame["seats"] if s["valid"] and s["state"] == "AVAILABLE"] == [
            "empty"
        ]


def test_continuous_item_exclusion():
    stats = pytest.importorskip("monitor.counts", reason="需 #149", exc_type=ModuleNotFoundError)
    for frame in stream():
        result = stats.count_states(
            frame, frame["roomId"], frame["layoutVersion"], ("desk", "maybe", "empty", "missing")
        )
        assert result == dict(AVAILABLE=1, UNKNOWN=2, RESERVED_BY_ITEM=1, OCCUPIED=0)
