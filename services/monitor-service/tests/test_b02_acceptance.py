"""TC-B-005/007/008。核对冻结样例和时效用例，业务逻辑来自 #136、#141。"""

from collections import Counter
from datetime import timedelta
from pathlib import Path

import pytest
import yaml


@pytest.fixture(scope="module")
def examples():
    path = Path(__file__).resolve().parents[3] / "contracts/openapi/module-b.yaml"
    spec = yaml.safe_load(path.read_text(encoding="utf-8-sig"))
    return {
        k: v["value"]["data"]
        for name, route in spec["paths"].items()
        if "/states/" in name
        for k, v in route["get"]["responses"]["200"]["content"]["application/json"]["examples"].items()
    }


def test_tc_b_008_same_observation_in_latest_and_history_examples(examples):
    latest = examples["current"]
    historical = {**latest, "source": "REPLAY"}
    assert examples["point"]["items"] == [historical]
    assert examples["window"]["items"][-1] == historical
    assert examples["noMatch"]["total"] == 0
    assert Counter(s["state"] for s in latest["seats"]) == dict(
        AVAILABLE=1, OCCUPIED=1, UNKNOWN=1, RESERVED_BY_ITEM=1
    )


@pytest.mark.parametrize("ttl", [90, 120])
def test_tc_b_007_subsecond_boundary(examples, ttl):
    read = pytest.importorskip("monitor.readback", reason="需 #141", exc_type=ModuleNotFoundError)
    # 冻结示例的结构不变，实时联调用模拟序列，历史回放保留原来源。
    frame = {**examples["current"], "source": "SIMULATED"}
    layout = read.Layout(frame["layoutVersion"], tuple(s["posId"] for s in frame["seats"]))
    boundary = read.instant(frame["captureTime"]) + timedelta(seconds=ttl)
    assert read.snapshot(frame, layout, False, boundary, ttl) == frame
    for ms in (1, 30000, 90000):
        expired = read.snapshot(frame, layout, False, boundary + timedelta(milliseconds=ms), ttl)
        assert expired["captureTime"] == frame["captureTime"]
        assert expired["publishTime"] == frame["publishTime"]
        assert expired["seats"] == examples["invalid"]["seats"]
    assert frame == {**examples["point"]["items"][0], "source": "SIMULATED"}


def test_tc_b_005_item_then_two_independent_samples(examples):
    core = pytest.importorskip("monitor.domain", reason="需 #136", exc_type=ModuleNotFoundError)
    read = pytest.importorskip("monitor.readback", reason="需 #141", exc_type=ModuleNotFoundError)
    t0 = read.instant(examples["current"]["captureTime"])
    flow = core.SeatSequence(("x",), photo=False)
    trace = []
    for n in range(3):
        sample = core.Sample(
            n, n * 750, t0 + timedelta(seconds=30 * n), n * 30000, {"x": core.Observation(n > 0, True)}
        )
        seat = flow.accept(sample)["x"]
        trace.append((seat.state, seat.valid))
    assert trace == [("RESERVED_BY_ITEM", True), ("UNKNOWN", True), ("OCCUPIED", True)]
