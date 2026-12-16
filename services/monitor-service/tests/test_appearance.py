"""TN-B-001 标定隔离、阴影、物品优先和采样确认。"""

from datetime import UTC, datetime, timedelta
from io import BytesIO

import numpy as np
import pytest

from monitor.appearance import SeatAppearance, classify
from monitor.calibration import build_reference


def obs(n=1):
    return np.full((n, 3, 10, 10, 3), 100, dtype=np.uint8)


def predict(chairs, labels, raw="f"):
    return classify(chairs, np.stack([obs() for _ in labels]), np.array([[x] for x in labels]), raw)


def test_light_requires_three_free_and_no_people_or_items():
    dim = obs()
    dim[:, 2] = 44
    assert predict(dim, "fffff") == "f"
    assert predict(dim, "ffuff") == "u"
    assert predict(dim, "ffffc") == "u"
    assert predict(dim, "ffffp") == "u"
    assert predict(dim, "fffff", "u") == "u"
    dim[:, 2, :, :, 0] = 100
    assert predict(dim, "fffff") == "u"


def test_no_vote_overrides_positive_observation():
    assert predict(obs(), "fffff", "c") == "c"
    assert predict(obs(), "fffff", "p") == "p"
    assert predict(obs(), "fuucu", "f") == "u"
    assert predict(obs(), "uuuuu", "f") == "u"
    assert predict(obs(), "ccccc", "f") == "c"
    assert predict(np.zeros_like(obs()), "fffff", "u") == "u"


def test_missing_or_invalid_source():
    with pytest.raises(ValueError):
        predict(obs(), "fffff", "x")
    with pytest.raises(ValueError):
        predict(obs(), "fffz")
    with pytest.raises(ValueError):
        predict(obs(2), "fff")
    with pytest.raises(ValueError):
        predict(obs().astype(float), "fffff")


INFO = dict(camera="test", version="v1", positions=("a", "b", "c", "d"))


def fixture():
    samples = [(str(i) * 64, obs(4), "fpcu") for i in range(5)]
    output = BytesIO()
    assert build_reference(output, samples, excluded_digests={"a" * 64}, **INFO) == 5
    output.seek(0)
    return output


@pytest.mark.parametrize(
    "override", [dict(camera="other"), dict(version="v2"), dict(positions=("b", "a", "c", "d"))]
)
def test_no_reuse_across_layouts(override):
    with pytest.raises(ValueError):
        SeatAppearance(fixture(), **(INFO | override))


def test_no_eval_leakage():
    frame = ("b" * 64, obs(4), "fpcu")
    for samples, exclude in (([frame], {"b" * 64}), ([frame, frame], {"a" * 64}), ([frame], set())):
        with pytest.raises(ValueError):
            build_reference(BytesIO(), samples, excluded_digests=exclude, **INFO)
    with np.load(fixture(), allow_pickle=False) as contents:
        assert set(contents.files) == {"model", "camera", "version", "ids", "vectors", "classes"}


def test_confidence_and_temporal_confirmation():
    pytest.importorskip("monitor.provenance", reason="需 #153", exc_type=ModuleNotFoundError)
    domain = pytest.importorskip("monitor.domain", reason="需 #136", exc_type=ModuleNotFoundError)
    model = SeatAppearance(fixture(), **INFO)
    detections = model.detect(obs(4), "ffff", dict.fromkeys("abcd", 0.92))
    assert detections["a"].confidence == 0.92
    assert all(detections[key].confidence is None for key in "bcd")
    seq = domain.SeatSequence(model.positions, False)
    start = datetime.now(UTC)
    for n in (0, 1):
        result = seq.accept(
            domain.Sample(n, n * 750, start + timedelta(seconds=n * 30), n * 30000, detections)
        )
        assert [result[key].state for key in model.positions] == [
            "AVAILABLE",
            "OCCUPIED" if n else "UNKNOWN",
            "RESERVED_BY_ITEM",
            "UNKNOWN",
        ]
        assert not result["d"].valid


@pytest.mark.parametrize("detected", ["p", "c"])
@pytest.mark.parametrize("candidate", ["f", "p", "c", "u"])
@pytest.mark.parametrize("desk_level", [100, 44])
def test_positive_detection_wins_over_every_neighbour(detected, candidate, desk_level):
    current = obs()
    current[:, 2] = desk_level
    assert predict(current, candidate * 5, detected) == detected


def test_mixed_positive_and_negative_seats_stay_independent():
    reference = np.stack([obs(4) for _ in range(5)])
    labels = np.array([list("ufcp")] * 5)
    current = obs(4)
    current[1, 2] = 44
    assert classify(current, reference, labels, "pcpc") == "pcpc"


def test_position_count_checked_before_classification():
    model = SeatAppearance(fixture(), **INFO)
    with pytest.raises(ValueError, match="座位数量发生变化"):
        model.detect(obs(4), "ff")
