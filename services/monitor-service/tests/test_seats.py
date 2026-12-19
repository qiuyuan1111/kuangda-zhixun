from dataclasses import replace
from datetime import UTC, datetime, timedelta

from monitor.domain import Observation, Sample, SeatSequence


def frame(n, person=True):
    return Sample(
        n,
        n * 750,
        datetime(2023, 1, 1, tzinfo=UTC) + timedelta(seconds=n * 30),
        n * 30000,
        {
            "a": Observation(person, False),
            "b": Observation(False, True),
            "c": Observation(None, None, "OCCLUDED"),
            "d": Observation(False, False),
        },
    )


def test_photo_four_states_and_missing_position():
    sequence = SeatSequence(tuple("abcde"), photo=True)
    result = sequence.accept(frame(0))
    assert [s.state for s in result.values()] == [
        "OCCUPIED",
        "RESERVED_BY_ITEM",
        "UNKNOWN",
        "AVAILABLE",
        "UNKNOWN",
    ]
    assert [s.valid for s in result.values()] == [True, True, False, True, False]
    assert sequence.accept(frame(1)) is None


def test_video_confirmation_uses_independent_samples():
    sequence = SeatSequence(("a",), photo=False)
    assert sequence.accept(frame(0, False))["a"].state == "AVAILABLE"
    assert sequence.accept(frame(1))["a"].as_payload("a") == {
        "posId": "a",
        "state": "UNKNOWN",
        "valid": True,
    }
    assert sequence.accept(frame(1)) is None
    assert sequence.accept(replace(frame(2), frame_seq=750)) is None
    assert sequence.accept(replace(frame(2), media_ms=30000)) is None
    assert sequence.accept(frame(0)) is None
    assert sequence.accept(frame(2))["a"].state == "OCCUPIED"
    assert sequence.accept(frame(4))["a"].state == "UNKNOWN"
    assert not sequence.accept(replace(frame(5), observations={}))["a"].valid
    assert sequence.accept(frame(6))["a"].state == "UNKNOWN"
    assert SeatSequence(("a",), photo=False).accept(frame(7))["a"].state == "UNKNOWN"


def test_item_persists_and_occlusion_breaks_confirmation():
    seq = SeatSequence(("a", "b"), photo=False)
    assert seq.accept(frame(0))["b"].state == "RESERVED_BY_ITEM"
    sample = frame(1)
    sample.observations["a"] = Observation(True, None, "INFERENCE_FAILED")
    states = seq.accept(sample)
    assert states["b"].state == "RESERVED_BY_ITEM"
    assert not states["a"].valid and states["a"].state == "UNKNOWN"
    assert seq.accept(frame(2))["a"].state == "UNKNOWN"


def test_missing_media_round_breaks_confirmation_even_with_adjacent_numbers():
    seq = SeatSequence(("a",), photo=False)
    seq.accept(frame(0))
    assert seq.accept(replace(frame(2), number=1))["a"].state == "UNKNOWN"


def test_variable_frame_timestamps_use_adjacent_sampling_periods():
    seq = SeatSequence(("a",), photo=False)
    states = []
    for n, ms in enumerate([0, 30041, 60004, 60042, 120000, 150050]):
        sample = replace(
            frame(n), media_ms=ms, capture_time=frame(0).capture_time + timedelta(milliseconds=ms)
        )
        states.append(seq.accept(sample)["a"].state)
    assert states == ["UNKNOWN", "OCCUPIED", "OCCUPIED", "UNKNOWN", "UNKNOWN", "OCCUPIED"]
