"""实拍回放只连接授权任务和历史观测，CI 不需要私有录像或权重。"""

import hashlib
import json
from datetime import UTC, date, datetime, timedelta
from types import SimpleNamespace
from unittest.mock import Mock

import pytest
from pydantic import ValidationError

from monitor.application import Asset
from monitor.domain import Fault, Task
from monitor.provenance import Detection
from monitor.replay import Binding, BoundResource, ReplayWorker
from monitor.streaming import SourceFrame


def spec(**overrides):
    return (
        dict(
            room_id="room",
            camera_id="camera",
            calibration="version",
            layout_version=1,
            small=True,
            confirmed=False,
            positions={"P1": "b", "P2": "a", "P3": None},
        )
        | overrides
    )


def task(**overrides):
    return Task(
        **(
            dict(
                room_id="room",
                camera_id="camera",
                layout_version=1,
                date=date(2026, 1, 1),
                slot="S3",
                media_ref="clip",
                source="REPLAY",
                input_kind="VIDEO",
            )
            | overrides
        )
    )


def bundle(root, **values):
    path = root / "videos"
    path.mkdir()
    clip = path / "clip.mp4"
    clip.write_bytes(b"input")
    manifest = dict(
        modelVersion="version-1",
        hashes={"videos/clip.mp4": hashlib.sha256(b"input").hexdigest()},
        media={"clip": spec(**values)},
    )
    (root / "bindings.json").write_text(json.dumps(manifest), encoding="utf-8")
    return ReplayWorker(root, testing=True)


def test_approved_only_and_layout_integrity():
    resource = Mock()
    resource.positions.return_value = ("P2", "P3", "P1")
    bound = BoundResource(resource, Binding(**spec()), "clip", False)
    with pytest.raises(Fault, match="40301"):
        bound.positions(task(), "trace")
    resource.positions.assert_not_called()
    approved = BoundResource(resource, Binding(**spec(confirmed=True)), "clip", False)
    assert approved.positions(task(), "trace") == ("P2", "P3", "P1")
    for positions in (("P1", "P2"), ("P1", "P2", "OTHER"), ("P1", "P2", "P3", "P3")):
        resource.positions.return_value = positions
        with pytest.raises(Fault, match="40901"):
            approved.positions(task(), "trace")


@pytest.mark.parametrize(
    "change",
    [
        dict(source="SIMULATED"),
        dict(input_kind="PHOTO"),
        dict(room_id="somewhere"),
        dict(camera_id="else"),
        dict(layout_version=2),
        dict(media_ref="other"),
    ],
)
def test_wrong_task_never_starts(change):
    resource = Mock()
    bound = BoundResource(resource, Binding(**spec()), "clip", True)
    with pytest.raises(Fault, match="40301"):
        bound.positions(task(**change), "trace")
    resource.positions.assert_not_called()


def test_bindings_are_unique_and_only_reference_calibrated_positions():
    with pytest.raises(ValidationError):
        Binding(**spec(camera_id="../camera"))
    for bad in [{"P1": None}, {"P1": "b", "P2": "b"}, {"P1": "other"}]:
        with pytest.raises(ValueError):
            Binding(**spec(positions=bad)).validate_keys(("a", "b"))
    Binding(**spec()).validate_keys(("a", "b"))


def test_integrity_and_paths(tmp_path):
    root = tmp_path / "root"
    root.mkdir()
    service = bundle(root)
    assert service.checked("videos/clip.mp4").read_bytes() == b"input"
    (root / "videos/clip.mp4").write_bytes(b"replaced")
    with pytest.raises(ValueError):
        service.checked("videos/clip.mp4")
    (tmp_path / "outside").write_bytes(b"outside")
    with pytest.raises(ValueError):
        service.file("../outside")
    for ref in ("../clip", "missing", "clip.mp4"):
        with pytest.raises(Fault):
            service.binding(ref)


def backend():
    runs = Mock()
    runs.pending.return_value = {k: v for k, v in vars(task()).items() if k != "camera_id"}
    runs.start.return_value = 123
    resource = Mock()
    resource.positions.return_value = ("P3", "P1", "P2")
    catalog = {"clip": Asset("room", "VIDEO", "REPLAY", "camera")}
    return runs, resource, catalog


def test_real_worker_writes_only_history_and_confirms_twice(tmp_path, monkeypatch):
    service = bundle(tmp_path)
    runs, resource, catalog = backend()
    origin = datetime(2026, 1, 1, tzinfo=UTC)
    monkeypatch.setattr(
        "monitor.replay.datetime",
        SimpleNamespace(now=Mock(side_effect=[origin, origin + timedelta(seconds=1)])),
    )
    observations = {"a": Detection(True, False, 0.9), "b": Detection(False, True, 0.7)}
    view = SimpleNamespace(observe=lambda *_: observations)
    monkeypatch.setattr(service, "prepare", lambda ref: ("clip", view))
    monkeypatch.setattr(
        "monitor.replay.mp4",
        lambda path, n: [SourceFrame(0, 0, object()), SourceFrame(750, 30004, object())],
    )
    service.run(runs, resource, catalog, 7, count=2)
    runs.start.assert_called_once_with(7, task(), "version-1")
    assert runs.record.call_count == 2
    first, last = runs.record.call_args_list
    assert first.args[2]["P2"].state == "UNKNOWN"
    assert last.args[2]["P2"].state == "OCCUPIED"
    assert last.args[2]["P1"].state == "RESERVED_BY_ITEM"
    assert last.args[2]["P3"].state == "UNKNOWN" and not last.args[2]["P3"].valid
    assert last.args[1].media_ms == 30004 and last.args[1].observations["P2"].confidence == 0.9
    runs.finish.assert_called_once_with(7, 123, "DONE")
    runs.publish.assert_not_called()


def test_decoder_failure_ends_session(tmp_path, monkeypatch):
    service = bundle(tmp_path)
    runs, resource, catalog = backend()
    monkeypatch.setattr(service, "prepare", lambda ref: ("clip", None))
    monkeypatch.setattr("monitor.replay.mp4", Mock(side_effect=OSError("decode")))
    with pytest.raises(OSError):
        service.run(runs, resource, catalog, 7)
    runs.finish.assert_called_once_with(7, 123, "FAILED")
    runs.record.assert_not_called()


def test_missing_authorization_stops_before_reading_files(tmp_path, monkeypatch):
    service = bundle(tmp_path)
    runs, resource, catalog = backend()
    prepare = Mock()
    monkeypatch.setattr(service, "prepare", prepare)
    for assets in (
        {},
        {"clip": Asset("other", "VIDEO", "REPLAY", "camera")},
        {"clip": Asset("room", "SEQUENCE", "SIMULATED", "camera")},
    ):
        with pytest.raises(Fault, match="40301"):
            service.run(runs, resource, assets, 7)
    prepare.assert_not_called()
    runs.start.assert_not_called()


def test_registration_failure_does_not_create_free_seats():
    pytest.importorskip("cv2")
    import numpy as np

    from monitor.vision import CalibratedView

    view = object.__new__(CalibratedView)
    view.keys = ("a", "b")
    detector = Mock()
    with pytest.raises(ValueError):
        view.observe(np.zeros((64, 64, 3), dtype=np.uint8), detector)
    view._register = lambda image: None
    values = view.observe(np.zeros((1080, 1920, 3), dtype=np.uint8), detector)
    assert all(d.person is None and d.reason == "REGISTRATION_FAILED" for d in values.values())
    detector.detect.assert_not_called()


def test_replay_rejects_invalid_capture_clock(tmp_path, monkeypatch):
    service = bundle(tmp_path)
    runs, resource, catalog = backend()
    view = SimpleNamespace(
        observe=lambda *_: {"a": Detection(False, False, None), "b": Detection(False, False, None)}
    )
    monkeypatch.setattr(service, "prepare", lambda ref: ("clip", view))
    monkeypatch.setattr(
        "monitor.replay.mp4", lambda path, n: [SourceFrame(0, 0, None), SourceFrame(750, 30000, None)]
    )
    at = datetime(2026, 1, 1, tzinfo=UTC)
    monkeypatch.setattr("monitor.replay.datetime", SimpleNamespace(now=lambda _: at))
    with pytest.raises(ValueError, match="时间递增"):
        service.run(runs, resource, catalog, 7, count=2)
    runs.finish.assert_called_once_with(7, 123, "FAILED")
    runs.record.assert_called_once()


@pytest.mark.parametrize("count", [0, 21])
def test_invalid_sample_count_does_not_open_media(tmp_path, monkeypatch, count):
    worker = bundle(tmp_path)
    runs, resource, catalog = backend()
    prepare = Mock()
    monkeypatch.setattr(worker, "prepare", prepare)
    with pytest.raises(ValueError, match="采样数"):
        worker.run(runs, resource, catalog, 7, count=count)
    prepare.assert_not_called()
    runs.start.assert_not_called()


@pytest.mark.parametrize("seq,media_ms", [(0, 30000), (2, 20000), (3, 60000)])
def test_duplicate_or_skipped_media_buckets_do_not_confirm_a_person(
    tmp_path, monkeypatch, seq, media_ms
):
    worker = bundle(tmp_path)
    runs, resource, catalog = backend()
    view = Mock()
    view.observe.return_value = {"a": Detection(True, False, 0.9), "b": Detection(False, False, 0.9)}
    monkeypatch.setattr(worker, "prepare", lambda ref: ("clip", view))
    monkeypatch.setattr(
        "monitor.replay.mp4", lambda path, n: [SourceFrame(0, 0, None), SourceFrame(seq, media_ms, None)]
    )
    start = datetime(2026, 1, 1, tzinfo=UTC)
    monkeypatch.setattr(
        "monitor.replay.datetime",
        SimpleNamespace(now=Mock(side_effect=[start, start + timedelta(seconds=1)])),
    )
    with pytest.raises(ValueError, match="时间递增|采样周期缺失"):
        worker.run(runs, resource, catalog, 7, count=2)
    assert view.observe.call_count == 1
    runs.record.assert_called_once()
    assert runs.record.call_args.args[2]["P2"].state == "UNKNOWN"
    runs.finish.assert_called_once_with(7, 123, "FAILED")
    runs.publish.assert_not_called()
