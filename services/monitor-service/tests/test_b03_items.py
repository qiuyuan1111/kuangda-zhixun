"""TC-B-003/004。只有后续有效观测才能证实物品已移走。"""

import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator


def test_published_item_can_never_be_invalid():
    schema = Path(__file__).resolve().parents[3] / "contracts/asyncapi/schemas/seat_state_published.json"
    seat = json.loads(schema.read_text(encoding="utf-8-sig"))["properties"]["payload"]["properties"][
        "seats"
    ]["items"]
    validate = Draft202012Validator(seat)
    item = {"posId": "desk", "state": "RESERVED_BY_ITEM", "valid": True}
    assert validate.is_valid(item)
    assert not validate.is_valid({**item, "valid": False})


@pytest.mark.parametrize("rounds", [1, 2, 20, 61, 121])
def test_no_automatic_release(rounds):
    d = pytest.importorskip("monitor.domain", reason="需 #136", exc_type=ModuleNotFoundError)
    seq = d.SeatSequence(("desk",), photo=False)
    origin = datetime(2026, 1, 1, tzinfo=UTC)

    def observe(n, item):
        obs = d.Observation(False, item)
        result = seq.accept(
            d.Sample(n, 750 * n, origin + timedelta(seconds=30 * n), 30000 * n, {"desk": obs})
        )
        return result["desk"].as_payload("desk")

    for n in range(rounds):
        assert observe(n, True) == {"posId": "desk", "state": "RESERVED_BY_ITEM", "valid": True}
    assert observe(rounds, None) == {"posId": "desk", "state": "UNKNOWN", "valid": False}
    assert observe(rounds + 1, True)["state"] == "RESERVED_BY_ITEM"
    assert observe(rounds + 2, False) == {"posId": "desk", "state": "AVAILABLE", "valid": True}
