"""US-B-001 验收。使用 #136 的领域对象与冻结契约，输入为人工定义的观测。"""

import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest
import yaml
from jsonschema import Draft202012Validator

CONTRACTS = Path(__file__).resolve().parents[3] / "contracts"
START = datetime(2026, 12, 16, 2, tzinfo=UTC)


@pytest.fixture(scope="module")
def domain():
    return pytest.importorskip(
        "monitor.domain", reason="需先合入任务 71277567（PR #136）", exc_type=ModuleNotFoundError
    )


@pytest.fixture(scope="module")
def schemas():
    http = yaml.safe_load((CONTRACTS / "openapi/module-b.yaml").read_text(encoding="utf-8-sig"))
    event = json.loads(
        (CONTRACTS / "asyncapi/schemas/seat_state_published.json").read_text(encoding="utf-8-sig")
    )
    return [
        Draft202012Validator(http["components"]["schemas"]["BSeat"]),
        Draft202012Validator(event["properties"]["payload"]["properties"]["seats"]["items"]),
    ]


def test_invalid_position_is_never_available(schemas):
    for schema in schemas:
        for state in ["AVAILABLE", "OCCUPIED", "RESERVED_BY_ITEM", "UNKNOWN"]:
            seat = {"posId": "P", "state": state, "valid": False}
            assert schema.is_valid(seat) == (state == "UNKNOWN")


def sample(domain, n, observations):
    return domain.Sample(n, 750 * n, START + timedelta(seconds=30 * n), 30000 * n, observations)


def test_tc_b_001_photo_matches_both_contracts(domain, schemas):
    obs = domain.Observation
    data = {
        "P1": obs(False, False),
        "P2": obs(True, True),
        "P3": obs(False, True),
        "P4": obs(None, None),
    }
    sequence = domain.SeatSequence(tuple(data), photo=True)
    result = sequence.accept(sample(domain, 0, data))
    for pos, expected in zip(
        data, ("AVAILABLE", "OCCUPIED", "RESERVED_BY_ITEM", "UNKNOWN"), strict=True
    ):
        payload = result[pos].as_payload(pos)
        assert payload == {"posId": pos, "state": expected, "valid": pos != "P4"}
        for schema in schemas:
            schema.validate(payload)
    assert sequence.accept(sample(domain, 1, data)) is None


@pytest.mark.parametrize("fault", ["OCCLUDED", "INFERENCE_FAILED", "missing"])
def test_tc_b_002_failure_invalidates_only_the_affected_seat(domain, fault):
    obs = domain.Observation
    sequence = domain.SeatSequence(("desk", "next"), photo=False)
    both = {"desk": obs(True, False), "next": obs(True, False)}
    sequence.accept(sample(domain, 0, both))
    failed = {"next": both["next"]}
    if fault != "missing":
        failed["desk"] = obs(True, True, fault)
    result = sequence.accept(sample(domain, 1, failed))
    assert result["desk"].as_payload("desk") == {"posId": "desk", "state": "UNKNOWN", "valid": False}
    assert result["next"].state == "OCCUPIED"
    assert sequence.accept(sample(domain, 2, both))["desk"].state == "UNKNOWN"


def test_tc_b_014_reconnect_and_layout_do_not_confirm_a_different_seat(domain):
    seq = domain.SeatSequence(("P", "Q"), photo=False)
    obs = domain.Observation
    states = []
    for n in range(3):
        frame = sample(domain, n, {"P": obs(n > 0, False), "Q": obs(n == 0, False)})
        result = seq.accept(frame)
        states.append(result["P"].state)
        assert result["P"].valid
        assert seq.accept(frame) is None
    assert states == ["AVAILABLE", "UNKNOWN", "OCCUPIED"]
    for layout in (("P", "Q"), ("other", "P")):
        fresh = domain.SeatSequence(layout, photo=False)
        result = fresh.accept(sample(domain, 3, {"P": obs(True, False)}))
        assert result["P"].state == "UNKNOWN"
