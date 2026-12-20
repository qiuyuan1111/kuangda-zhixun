import pytest

from monitor.counts import count_states


def mixed():
    return {
        "roomId": "R",
        "layoutVersion": 2,
        "seats": [
            {"posId": str(n), "state": state, "valid": n != 4}
            for n, state in enumerate(
                ("AVAILABLE", "OCCUPIED", "RESERVED_BY_ITEM", "UNKNOWN", "UNKNOWN")
            )
        ],
    }


def test_count_only_confirmed_available():
    frame = mixed()
    counts = count_states(frame, "R", 2, "01234")
    assert counts == dict(AVAILABLE=1, OCCUPIED=1, RESERVED_BY_ITEM=1, UNKNOWN=2)
    frame["seats"][0]["valid"] = False
    assert count_states(frame, "R", 2, "01234")["AVAILABLE"] == 0
    assert frame["seats"][0]["state"] == "AVAILABLE"


@pytest.mark.parametrize(
    "room,version,positions",
    [("Q", 2, "01234"), ("R", 3, "01234"), ("R", 2, "00123"), ("R", 2, "0123"), ("R", 2, "012345")],
)
def test_wrong_scope_or_incomplete_frame(room, version, positions):
    with pytest.raises(ValueError):
        count_states(mixed(), room, version, positions)


def test_repeat_position():
    frame = mixed()
    frame["seats"][-1]["posId"] = "0"
    with pytest.raises(ValueError):
        count_states(frame, "R", 2, "01234")
