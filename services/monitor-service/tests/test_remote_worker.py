import hashlib
import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from monitor.domain import Sample
from monitor.provenance import Detection
from monitor.remote import (
    DEFAULT_CODE_RELEASE,
    DEFAULT_WORKER_VERSION,
    Endpoint,
    RemoteError,
    RemoteVision,
    RemoteWorker,
    build_ssh_command,
    canonical_bytes,
    manifest_digest,
    manifest_digests,
    validate_health,
    validate_infer,
)
from monitor.replay import Manifest

SPEC = {
    "room_id": "B2-B204",
    "camera_id": "B204",
    "layout_version": 2,
    "calibration": "B204-v0.2",
    "small": False,
    "confirmed": True,
    "positions": {"P1": "a", "P2": "b"},
}


def manifest():
    return Manifest.model_validate(
        {
            "modelVersion": "cpu-v1-c023bb8e3d-3bf43c08d4",
            "hashes": {"a": "0" * 64},
            "media": {"L01": SPEC},
        }
    )


def health(result=None):
    base = {
        "site": "ECS",
        "platform": "Linux",
        "clips": 1,
        "runtime": DEFAULT_CODE_RELEASE,
        "digest": "digest",
        "model": "cpu-v1-c023bb8e3d-3bf43c08d4",
        "pictures": False,
    }
    if result:
        base.update(result)
    return base


def infer_result(**overrides):
    base = {
        "ref": "L01",
        "n": 1,
        "seq": 12,
        "media": 30010,
        "captured": "2026-12-24T14:50:07.960+00:00",
        "preview": "a" * 64,
        "model": "cpu-v1-c023bb8e3d-3bf43c08d4",
        "elapsed": 1200,
        "rows": {
            "P1": [True, False, 0.9, None],
            "P2": [None, None, None, "UNMAPPED"],
        },
    }
    base.update(overrides)
    return base


def test_endpoint_requires_global_host_and_seatview(tmp_path):
    for payload in (
        {"host": "127.0.0.1", "user": "seatview", "port": 22222},
        {"host": "1.1.1.1", "user": "root", "port": 22222},
        {"host": "1.1.1.1", "user": "seatview", "port": 0},
    ):
        path = tmp_path / "endpoint.json"
        path.write_text(json.dumps(payload), encoding="utf-8")
        with pytest.raises(ValueError):
            Endpoint.read(path)


def test_ssh_command_pins_host_and_port(tmp_path):
    host_key = tmp_path / "host.pub"
    host_key.write_text("pin", encoding="utf-8")
    identity = tmp_path / "id_ed25519"
    identity.write_text("key", encoding="utf-8")
    cmd = build_ssh_command(
        Endpoint("1.1.1.1", "seatview", 22222),
        host_key,
        identity,
        ssh="ssh-test",
    )
    assert cmd[0] == "ssh-test"
    assert cmd[cmd.index("-p") + 1] == "22222"
    assert "StrictHostKeyChecking=yes" in cmd
    assert "HostKeyAlias=seat-vision" in cmd
    assert "HostKeyAlgorithms=ssh-ed25519" in cmd
    assert "PasswordAuthentication=no" in cmd
    assert "ForwardAgent=no" in cmd
    assert "ClearAllForwardings=yes" in cmd
    assert "BatchMode=yes" in cmd
    assert any(host_key.resolve().as_posix() in x for x in cmd)
    assert cmd[-2:] == ["seatview@1.1.1.1", "campus-vision-v1"]
    with pytest.raises(ValueError):
        build_ssh_command(
            Endpoint("1.1.1.1", "seatview", 22222),
            host_key,
            identity,
            worker_version="unknown",
            ssh="ssh-test",
        )


@pytest.mark.parametrize(
    "change",
    [
        {"site": "LOCAL"},
        {"platform": "Windows"},
        {"clips": 2},
        {"runtime": "other"},
        {"digest": "other"},
        {"model": "other"},
        {"pictures": None},
        {"pictures": True},
        {"site": None},
    ],
)
def test_health_rejects_mismatch(change):
    with pytest.raises(ValueError):
        validate_health(
            health(change),
            digest="digest",
            manifest=manifest(),
            code_release=DEFAULT_CODE_RELEASE,
        )


def test_health_accepts_exact_manifest():
    item = manifest()
    assert (
        validate_health(health(), digest="digest", manifest=item, code_release=DEFAULT_CODE_RELEASE)[
            "clips"
        ]
        == 1
    )


def test_infer_parses_detection_and_forbids_images():
    item = manifest()
    sample, raw = validate_infer(
        infer_result(), ref="L01", n=1, binding=item.media["L01"], manifest=item
    )
    assert sample.number == 1 and sample.frame_seq == 12 and sample.media_ms == 30010
    assert sample.observations["P1"] == Detection(True, False, 0.9, None)
    assert sample.observations["P2"] == Detection(None, None, None, "UNMAPPED")
    assert raw["elapsed"] == 1200


@pytest.mark.parametrize(
    "change",
    [
        {"jpeg": "AAAA"},
        {"frames": []},
        {"ref": "L02"},
        {"n": 2},
        {"media": 60010},
        {"captured": "2026-12-24T14:50:07"},
        {"preview": "bad"},
        {"model": "other"},
        {"rows": {"P1": [True, False, 0.9, None]}},
        {"rows": {"P1": [True, False, 1.2, None], "P2": [None, None, None, None]}},
        {"rows": {"P1": [True, False, True, None], "P2": [None, None, None, None]}},
        {"rows": {"P1": [True, False, 0.9, None], "P2": ["x", None, None, None]}},
        {"rows": {"P1": [True, False, 0.9, None], "P2": [None, None, None, "x" * 65]}},
    ],
)
def test_infer_rejects_invalid_payload(change):
    item = manifest()
    with pytest.raises(ValueError):
        validate_infer(infer_result(**change), ref="L01", n=1, binding=item.media["L01"], manifest=item)


class FakeVision:
    def __init__(self, samples):
        self.manifest = manifest()
        self.manifest_path = Path("bindings.json")
        self.samples = samples
        self.calls = []

    def infer(self, ref, n):
        self.calls.append((ref, n))
        return self.samples[n], {"elapsed": 1}


def test_remote_worker_samples_in_order():
    start = datetime(2026, 1, 1, tzinfo=UTC)
    samples = [
        Sample(0, 0, start, 0, {"P1": Detection(True, False, 0.9)}),
        Sample(1, 1, start + timedelta(seconds=30), 30000, {"P1": Detection(False, False, 0.9)}),
    ]
    vision = FakeVision(samples)
    worker = RemoteWorker(vision)
    assert worker.prepare("L01") == ("L01", None)
    assert list(worker.samples("L01", None, None, 2)) == samples
    assert vision.calls == [("L01", 0), ("L01", 1)]


def test_remote_worker_rejects_duplicate_clock(tmp_path):
    start = datetime(2026, 1, 1, tzinfo=UTC)
    samples = [
        Sample(0, 0, start, 0, {"P1": Detection(True, False, 0.9)}),
        Sample(1, 1, start, 30000, {"P1": Detection(True, False, 0.9)}),
    ]
    worker = RemoteWorker(FakeVision(samples))
    iterator = worker.samples("L01", None, None, 2)
    next(iterator)
    with pytest.raises(ValueError):
        next(iterator)


def _vision(tmp_path):
    bindings = tmp_path / "bindings.json"
    bindings.write_text(
        json.dumps({"modelVersion": "v", "hashes": {}, "media": {"L01": SPEC}}), encoding="utf-8"
    )
    endpoint = tmp_path / "endpoint.json"
    endpoint.write_text(
        json.dumps({"host": "1.1.1.1", "user": "seatview", "port": 22222}), encoding="utf-8"
    )
    host_key = tmp_path / "host.pub"
    host_key.write_text("pin", encoding="utf-8")
    identity = tmp_path / "id_ed25519"
    identity.write_text("key", encoding="utf-8")
    return RemoteVision(bindings=bindings, endpoint=endpoint, host_key=host_key, identity=identity)


class FakeProc:
    stdin = None

    def poll(self):
        return None

    def wait(self, timeout=None):
        return 0


def test_remote_vision_exchange_validates_health_and_infer(tmp_path):
    vision = _vision(tmp_path)
    vision._proc = FakeProc()  # type: ignore[assignment]
    responses = [{"ok": True, "result": health({"digest": vision.digest, "model": "v"})}, {"ok": False}]

    def exchange(payload):
        response = responses.pop(0)
        if response.get("ok") is False:
            raise RemoteError("识别服务请求失败")
        return response["result"]

    vision._exchange = exchange
    assert vision.health()["clips"] == 1
    with pytest.raises(RemoteError):
        vision.health()
    assert vision._proc is None


def test_remote_vision_rejects_unknown_clip(tmp_path):
    vision = _vision(tmp_path)
    with pytest.raises(ValueError):
        vision.infer("L02", 0)
    with pytest.raises(ValueError):
        vision.infer("L01", 20)


def test_manifest_digest_ignores_crlf():
    lf = b'{"a": 1}\n'
    crlf = b'{"a": 1}\r\n'
    assert canonical_bytes(crlf) == lf
    assert manifest_digest(crlf) == manifest_digest(lf)
    assert manifest_digest(crlf) in manifest_digests(crlf)
    assert manifest_digest(lf) in manifest_digests(crlf)


def test_worker_version_pin_matches_server_release():
    root = Path(__file__).resolve().parents[1]
    ecs = canonical_bytes((root / "remote_server/worker/ecs_vision.py").read_bytes())
    bindings = canonical_bytes((root / "remote/bindings.json").read_bytes())
    expected = "vision-" + hashlib.sha256(ecs + bindings).hexdigest()[:16]
    assert DEFAULT_WORKER_VERSION == expected == "vision-565bcfc61806abea"
    assert "ab-4c6fb1431bd3ec" in DEFAULT_CODE_RELEASE
    for path in ("remote_server/serve.py", "remote_server/setup.py", "remote_server/campus-ten.service"):
        assert expected in (root / path).read_text(encoding="utf-8")


def test_remote_vision_health_runs_before_first_infer(tmp_path):
    vision = _vision(tmp_path)
    vision._proc = FakeProc()  # type: ignore[assignment]
    calls = []

    def exchange(payload):
        calls.append(payload["op"])
        if payload["op"] == "health":
            return health({"digest": vision.digest, "model": "v"})
        return infer_result(ref="L01", n=0, media=0, model="v")

    vision._exchange = exchange
    vision.infer("L01", 0)
    assert calls == ["health", "infer"]
