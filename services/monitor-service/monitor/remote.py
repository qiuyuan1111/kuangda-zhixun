"""SSH client for the restricted campus-vision-v1 remote seat-recognition gateway."""

from __future__ import annotations

import hashlib
import ipaddress
import json
import os
import queue
import re
import shutil
import subprocess
import threading
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Any

from .domain import Sample
from .provenance import Detection
from .replay import Manifest, ReplayWorker
from .streaming import STEP

DEFAULT_WORKER_VERSION = "vision-9ceefb59ec0751ba"
DEFAULT_CODE_RELEASE = "ab-4c6fb1431bd3ec"
_ROW_FIELDS = {"ref", "n", "seq", "media", "captured", "preview", "model", "elapsed", "rows", "reused"}
_FORBIDDEN_RESULT_FIELDS = {"jpeg", "image", "frame", "picture", "pictures"}


class RemoteError(RuntimeError):
    """Remote gateway failure without leaking transport details."""


def canonical_bytes(data: bytes) -> bytes:
    return data.replace(b"\r\n", b"\n")


def manifest_digest(data: bytes) -> str:
    return hashlib.sha256(canonical_bytes(data)).hexdigest()


def manifest_digests(data: bytes) -> frozenset[str]:
    lf = canonical_bytes(data)
    crlf = lf.replace(b"\n", b"\r\n")
    return frozenset(hashlib.sha256(item).hexdigest() for item in (data, lf, crlf))


@dataclass(frozen=True)
class Endpoint:
    host: str
    user: str
    port: int

    @classmethod
    def read(cls, path: Path) -> Endpoint:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
        if not isinstance(data, dict):
            raise ValueError("连接配置必须为 JSON 对象")
        ip = ipaddress.IPv4Address(str(data.get("host", "")))
        user = data.get("user")
        port = data.get("port")
        if not ip.is_global or user != "seatview" or type(port) is not int or not 1 <= port <= 65535:
            raise ValueError("服务器连接配置有误")
        return cls(str(ip), user, port)


def build_ssh_command(
    endpoint: Endpoint,
    host_key: Path,
    identity: Path,
    worker_version: str = DEFAULT_WORKER_VERSION,
    ssh: str | None = None,
) -> list[str]:
    if worker_version != DEFAULT_WORKER_VERSION:
        raise ValueError("未知识别服务版本")
    pin = Path(host_key).resolve(strict=True)
    key = Path(identity).resolve(strict=True)
    if pin.is_dir() or key.suffix == ".pub":
        raise ValueError("主机公钥或私钥路径无效")
    executable = ssh or shutil.which("ssh")
    if not executable:
        raise RuntimeError("未找到 SSH 客户端")
    return [
        executable,
        "-F",
        "none",
        "-T",
        "-p",
        str(endpoint.port),
        "-i",
        str(key),
        "-o",
        "BatchMode=yes",
        "-o",
        "IdentitiesOnly=yes",
        "-o",
        "StrictHostKeyChecking=yes",
        "-o",
        "UserKnownHostsFile=" + pin.as_posix(),
        "-o",
        "GlobalKnownHostsFile=none",
        "-o",
        "HostKeyAlias=seat-vision",
        "-o",
        "HostKeyAlgorithms=ssh-ed25519",
        "-o",
        "UpdateHostKeys=no",
        "-o",
        "PasswordAuthentication=no",
        "-o",
        "ForwardAgent=no",
        "-o",
        "ClearAllForwardings=yes",
        "-o",
        "Compression=yes",
        "-o",
        "ConnectTimeout=10",
        "-o",
        "ServerAliveInterval=10",
        "-o",
        "ServerAliveCountMax=3",
        endpoint.user + "@" + endpoint.host,
        "campus-vision-v1",
    ]


def validate_health(
    result: Any,
    *,
    digest: str | frozenset[str],
    manifest: Manifest,
    code_release: str = DEFAULT_CODE_RELEASE,
) -> dict[str, Any]:
    if not isinstance(result, dict):
        raise ValueError("健康检查响应格式错误")
    required = ("site", "platform", "clips", "runtime", "digest", "model")
    if not all(key in result for key in required):
        raise ValueError("健康检查响应缺少字段")
    if (
        result.get("site") != "ECS"
        or result.get("platform") != "Linux"
        or result.get("runtime") != code_release
        or result.get("digest") not in ({digest} if isinstance(digest, str) else digest)
        or result.get("model") != manifest.modelVersion
        or result.get("clips") != len(manifest.media)
        or result.get("pictures") is not False
    ):
        raise ValueError("识别服务版本、授权范围或地址不匹配")
    return result


def validate_infer(
    result: Any,
    *,
    ref: str,
    n: int,
    binding: Any,
    manifest: Manifest,
) -> tuple[Sample, dict[str, Any]]:
    if not isinstance(result, dict) or _FORBIDDEN_RESULT_FIELDS & set(result):
        raise ValueError("推理响应格式错误或包含图像")
    if set(result) - _ROW_FIELDS:
        raise ValueError("推理响应包含未授权字段")
    try:
        captured = datetime.fromisoformat(result["captured"])
    except (KeyError, TypeError, ValueError) as exc:
        raise ValueError("推理采集时间无效") from exc
    if captured.tzinfo is None or captured.utcoffset() is None:
        raise ValueError("推理采集时间必须带时区")
    if (
        result.get("ref") != ref
        or type(result.get("n")) is not int
        or result["n"] != n
        or type(result.get("seq")) is not int
        or result["seq"] < 0
        or type(result.get("media")) is not int
        or result["media"] // STEP != n
        or result.get("model") != manifest.modelVersion
        or not isinstance(result.get("preview"), str)
        or not re.fullmatch(r"[0-9a-f]{64}", result["preview"])
    ):
        raise ValueError("推理响应元数据无效")
    rows = result.get("rows")
    if not isinstance(rows, dict) or set(rows) != set(binding.positions):
        raise ValueError("推理座位映射无效")
    observations: dict[str, Detection] = {}
    for pos, row in rows.items():
        if not isinstance(row, list) or len(row) != 4:
            raise ValueError("推理座位数据格式无效")
        person, item, confidence, reason = row
        if person is not None and type(person) is not bool:
            raise ValueError("person 字段无效")
        if item is not None and type(item) is not bool:
            raise ValueError("item 字段无效")
        if confidence is not None and (type(confidence) not in (int, float) or not 0 <= confidence <= 1):
            raise ValueError("confidence 字段无效")
        if reason is not None and (type(reason) is not str or len(reason) > 64):
            raise ValueError("reason 字段无效")
        observations[pos] = Detection(person, item, confidence, reason)
    return Sample(n, result["seq"], captured, result["media"], observations), result


class RemoteVision:
    """One pinned SSH session to the remote recognition gateway. Never returns images."""

    def __init__(
        self,
        *,
        bindings: Path,
        endpoint: Path,
        host_key: Path,
        identity: Path,
        worker_version: str = DEFAULT_WORKER_VERSION,
        code_release: str = DEFAULT_CODE_RELEASE,
        timeout: float = 30,
    ):
        self.manifest_path = Path(bindings)
        raw = self.manifest_path.read_bytes()
        self.manifest = Manifest.model_validate_json(raw)
        self.digest = manifest_digest(raw)
        self.digests = manifest_digests(raw)
        self.endpoint = Endpoint.read(Path(endpoint))
        self.host_key = Path(host_key)
        self.identity = Path(identity)
        self.worker_version = worker_version
        self.code_release = code_release
        self.timeout = timeout
        self._proc: subprocess.Popen[bytes] | None = None
        self._lines: queue.Queue[bytes | None] | None = None
        self._lock = threading.RLock()
        self._healthy = False

    def _spawn(self) -> None:
        command = build_ssh_command(self.endpoint, self.host_key, self.identity, self.worker_version)
        flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        proc = subprocess.Popen(
            command,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            creationflags=flags,
        )
        lines: queue.Queue[bytes | None] = queue.Queue(maxsize=4)

        def read_lines() -> None:
            try:
                while proc.stdout and (raw := proc.stdout.readline()):
                    lines.put(raw, timeout=2)
            except (OSError, ValueError, queue.Full):
                pass
            finally:
                try:
                    lines.put(None, timeout=1)
                except queue.Full:
                    pass

        threading.Thread(target=read_lines, daemon=True).start()
        self._proc, self._lines = proc, lines
        self._healthy = False

    def _exchange(self, payload: dict[str, Any]) -> Any:
        if self._proc is None or self._proc.stdin is None or self._lines is None:
            raise RemoteError("识别服务未连接")
        if self._proc.poll() is not None:
            raise RemoteError("识别服务已断开")
        line = (json.dumps(payload, separators=(",", ":")) + "\n").encode("utf-8")
        try:
            self._proc.stdin.write(line)
            self._proc.stdin.flush()
            raw = self._lines.get(timeout=self.timeout)
        except (OSError, queue.Empty) as exc:
            raise RemoteError("识别服务通信失败") from exc
        if not raw:
            raise RemoteError("识别服务无响应")
        try:
            answer = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            raise RemoteError("识别服务响应格式错误") from exc
        if not isinstance(answer, dict) or answer.get("ok") is not True or "result" not in answer:
            raise RemoteError("识别服务请求失败")
        return answer["result"]

    def close(self) -> None:
        proc, self._proc = self._proc, None
        self._lines = None
        self._healthy = False
        if proc is None:
            return
        try:
            if proc.stdin:
                proc.stdin.close()
        except OSError:
            pass
        try:
            proc.wait(timeout=2)
        except subprocess.TimeoutExpired:
            proc.terminate()
            try:
                proc.wait(timeout=3)
            except subprocess.TimeoutExpired:
                pass

    def __enter__(self) -> RemoteVision:
        return self

    def __exit__(self, *_args) -> None:
        self.close()

    def health(self) -> dict[str, Any]:
        with self._lock:
            try:
                if self._proc is None or self._proc.poll() is not None:
                    self._spawn()
                result = self._exchange({"op": "health"})
                validated = validate_health(
                    result,
                    digest=self.digests,
                    manifest=self.manifest,
                    code_release=self.code_release,
                )
                self._healthy = True
                return validated
            except Exception:
                self.close()
                raise

    def infer(self, ref: str, n: int) -> tuple[Sample, dict[str, Any]]:
        if ref not in self.manifest.media:
            raise ValueError("未授权的视频编号")
        if type(n) is not int or not 0 <= n < 20:
            raise ValueError("采样序号必须位于 0..19")
        with self._lock:
            try:
                if self._proc is None or self._proc.poll() is not None or not self._healthy:
                    self.health()
                result = self._exchange({"op": "infer", "ref": ref, "n": n})
                return validate_infer(
                    result,
                    ref=ref,
                    n=n,
                    binding=self.manifest.media[ref],
                    manifest=self.manifest,
                )
            except Exception:
                self.close()
                raise


class RemoteWorker(ReplayWorker):
    """ReplayWorker adapter backed by the remote recognition gateway."""

    def __init__(self, vision: RemoteVision, *, testing: bool = True):
        self.vision = vision
        self.manifest = vision.manifest
        self.testing = testing
        self.threads = 2
        self.root = vision.manifest_path.parent
        self._detector = None

    def prepare(self, ref: str):
        self.binding(ref)
        return ref, None

    def samples(self, ref, path, view, count):
        previous: Sample | None = None
        for n in range(count):
            sample, _ = self.vision.infer(ref, n)
            if previous and (
                sample.capture_time <= previous.capture_time
                or sample.frame_seq <= previous.frame_seq
                or sample.media_ms <= previous.media_ms
            ):
                raise ValueError("远端回放采样顺序无效")
            previous = sample
            yield sample


def _cli() -> int:
    import argparse

    parser = argparse.ArgumentParser(description="campus-vision-v1 远端识别桥接")
    parser.add_argument("--bindings", type=Path, required=True)
    parser.add_argument("--endpoint", type=Path, required=True)
    parser.add_argument("--host-key", type=Path, required=True)
    parser.add_argument("--identity", type=Path, default=None)
    parser.add_argument("--health", action="store_true")
    parser.add_argument("--task", type=int, nargs="+")
    parser.add_argument("--samples", type=int, default=20)
    args = parser.parse_args()
    identity = (
        args.identity
        or Path(os.environ.get("KZ_SSH_IDENTITY") or Path.home() / ".ssh" / "id_ed25519").expanduser()
    )
    with RemoteVision(
        bindings=args.bindings,
        endpoint=args.endpoint,
        host_key=args.host_key,
        identity=identity,
    ) as vision:
        if args.health or not args.task:
            result = vision.health()
            print(
                json.dumps(
                    {
                        "site": result["site"],
                        "clips": result["clips"],
                        "runtime": result["runtime"],
                        "model": result["model"],
                    },
                    ensure_ascii=False,
                )
            )
            return 0
        if not 1 <= args.samples <= 20:
            raise SystemExit("采样数须在 1..20")
        import httpx

        from .config import runtime_env
        from .infrastructure.access import Catalog
        from .infrastructure.mysql import MySQL
        from .infrastructure.observations import TestRuns
        from .infrastructure.resource import ResourceClient

        env = runtime_env(os.environ)
        runs = TestRuns(
            MySQL(
                {
                    "host": env["B_DB_HOST"],
                    "port": int(env["B_DB_PORT"]),
                    "user": env["B_DB_USER"],
                    "password": env["B_DB_PASSWORD"],
                    "database": "campus_monitor",
                },
                int(env["B_IDEMPOTENCY_HOURS"]),
            )
        )
        worker = RemoteWorker(vision)
        with httpx.Client(
            base_url=env["B_RESOURCE_URL"],
            headers={"Authorization": "Bearer " + env["B_SERVICE_TOKEN"]},
            trust_env=False,
        ) as client:
            for task_id in args.task:
                catalog = Catalog.read(Path(env["B_CATALOG"])).media
                worker.run(runs, ResourceClient(client), catalog, task_id, count=args.samples)
    return 0


if __name__ == "__main__":
    raise SystemExit(_cli())
