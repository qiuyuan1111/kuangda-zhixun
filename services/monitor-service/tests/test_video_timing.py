"""TC-B-011/014。使用无图像的源帧记录验证采样、确认和中断。"""

from threading import Event

import pytest

# 机位 L01 的前三个采样点，仅保留帧号与媒体时间（毫秒）。
POINTS = [(0, 0), (751, 30029), (1501, 60029)]


def test_fixture_covers_actual_drift():
    assert [ms // 30000 for _, ms in POINTS] == [0, 1, 2]
    assert POINTS[1][1] - POINTS[0][1] != 30000


@pytest.fixture
def stream():
    return pytest.importorskip(
        "monitor.streaming", reason="需要 #159 的采样器", exc_type=ModuleNotFoundError
    )


def test_independent_channels_confirm_adjacent_samples(stream):
    domain = pytest.importorskip(
        "monitor.domain", reason="需要 #136 的四态规则", exc_type=ModuleNotFoundError
    )

    def channel(cam, signals):
        seq = domain.SeatSequence(("p",), False)
        output = []

        def detect(camera, image):
            assert camera == cam
            return {"p": domain.Observation(image, False)}

        def publish(sample, seats):
            output.append((sample.number, sample.frame_seq, sample.capture_time, seats["p"].state))

        def source():
            for (frame, time), person in zip(POINTS, signals, strict=True):
                yield stream.SourceFrame(frame, time, person)

        return source, stream.processor(seq, detect, publish), output

    tasks = {
        "left": channel("left", [True, True, False]),
        "right": channel("right", [False, True, True]),
    }

    def accept(camera, *args):
        tasks[camera][1](camera, *args)

    assert stream.run_channels({k: v[0] for k, v in tasks.items()}, accept, paced=False) == {
        "left": 3,
        "right": 3,
    }
    for key, expected in (
        ("left", ["UNKNOWN", "OCCUPIED", "AVAILABLE"]),
        ("right", ["AVAILABLE", "UNKNOWN", "OCCUPIED"]),
    ):
        out = tasks[key][2]
        assert [row[3] for row in out] == expected
        assert [
            (n, frame, round((ts - out[0][2]).total_seconds() * 1000)) for n, frame, ts, _ in out
        ] == [(n, frame, ms) for n, (frame, ms) in enumerate(POINTS)]


@pytest.mark.parametrize("halt", [True, False])
def test_paused_or_duplicate_does_not_publish_again(stream, halt):
    stop = Event()
    seen = []

    def output(camera, n, when, frame):
        seen.append(n)
        if halt:
            stop.set()

    def frames():
        yield stream.SourceFrame(0, 0, None)
        yield stream.SourceFrame(0, 30000, None)

    result = stream.run_channels({"x": frames}, output, stop, paced=False)
    assert seen == [0]
    if halt:
        assert result["x"] == 1
    else:
        assert isinstance(result["x"], ValueError)
