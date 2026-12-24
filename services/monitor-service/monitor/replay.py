"""将授权录像送入 B 已有任务执行器，回放只写历史观测。"""

import argparse
import hashlib
import os
import re
from datetime import UTC, datetime
from pathlib import Path

import httpx
from pydantic import BaseModel, ConfigDict, Field

from .config import runtime_env
from .domain import Fault, Sample, Task
from .infrastructure.access import Catalog
from .infrastructure.mysql import MySQL
from .infrastructure.observations import TestRuns
from .infrastructure.resource import ResourceClient
from .provenance import Detection
from .streaming import STEP, mp4
from .worker import run_test


class Binding(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")
    room_id: str
    camera_id: str = Field(pattern=r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
    layout_version: int = Field(gt=0)
    calibration: str = Field(min_length=1)
    small: bool
    confirmed: bool
    positions: dict[str, str | None] = Field(min_length=1)

    def check(self, task, testing):
        if (task.source, task.input_kind, task.room_id, task.camera_id, task.layout_version) != (
            "REPLAY",
            "VIDEO",
            self.room_id,
            self.camera_id,
            self.layout_version,
        ) or not (self.confirmed or testing):
            raise Fault(40301)

    def validate_keys(self, keys):
        used = [key for key in self.positions.values() if key is not None]
        if not used or len(used) != len(set(used)) or not set(used).issubset(keys):
            raise ValueError("标定位置重复或缺失")

    def project(self, observations):
        missing = Detection(None, None, None, "UNMAPPED")
        return {
            pos: observations[key] if key is not None else missing for pos, key in self.positions.items()
        }


class Manifest(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")
    modelVersion: str = Field(min_length=1, max_length=64)
    hashes: dict[str, str]
    media: dict[str, Binding]


class BoundResource:
    """在申请会话前对照 A 的真实位置集合，禁止用列表顺序拼接。"""

    def __init__(self, resource, binding, media_ref, testing):
        self.resource, self.binding, self.media_ref, self.testing = resource, binding, media_ref, testing

    def positions(self, task, trace):
        if task.media_ref != self.media_ref:
            raise Fault(40301)
        self.binding.check(task, self.testing)
        positions = self.resource.positions(task, trace)
        if (
            len(positions) != len(self.binding.positions)
            or set(positions) != self.binding.positions.keys()
        ):
            raise Fault(40901)
        return positions


class ReplayWorker:
    def __init__(self, root: Path, threads=2, *, testing=False):
        self.root = root.resolve(strict=True)
        self.manifest = Manifest.model_validate_json(self.file("bindings.json").read_bytes())
        self.threads = threads
        self.testing = testing
        self._detector = None

    def file(self, name):
        path = (self.root / name).resolve(strict=True)
        if not path.is_relative_to(self.root) or not path.is_file():
            raise ValueError("文件不在授权目录")
        return path

    def checked(self, name):
        path = self.file(name)
        with path.open("rb") as fp:
            if hashlib.file_digest(fp, "sha256").hexdigest() != self.manifest.hashes.get(name):
                raise ValueError("素材或模型校验失败")
        return path

    def binding(self, ref):
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,254}", ref) or ref not in self.manifest.media:
            raise Fault(40301)
        return self.manifest.media[ref]

    def prepare(self, ref):
        from .vision import CalibratedView, Detector

        binding = self.binding(ref)
        if not binding.confirmed and not self.testing:
            raise Fault(40301)
        path = self.checked(f"videos/{ref}.mp4")
        view = CalibratedView(
            self.checked(f"models/{binding.camera_id}.npz"),
            binding.camera_id,
            binding.calibration,
            binding.small,
        )
        binding.validate_keys(view.keys)
        if self._detector is None:
            self._detector = Detector(
                self.checked("models/general.onnx"), self.checked("models/person.onnx"), self.threads
            )
        return path, view

    def samples(self, ref, path, view, count):
        binding = self.binding(ref)
        previous = None
        for n, frame in enumerate(mp4(path, count)):
            captured = datetime.now(UTC)
            if previous and (
                captured <= previous[0] or frame.seq <= previous[1] or frame.media_ms <= previous[2]
            ):
                raise ValueError("回放采样未按时间递增")
            if frame.media_ms // STEP != n:
                raise ValueError("回放采样周期缺失")
            previous = (captured, frame.seq, frame.media_ms)
            values = view.observe(frame.image, self._detector)
            yield Sample(n, frame.seq, captured, frame.media_ms, binding.project(values))

    def run(self, runs, resource, catalog, task_id, *, count=20):
        row = runs.pending(task_id)
        ref = row["media_ref"]
        binding = self.binding(ref)
        asset = catalog.get(ref)
        if (
            not asset
            or (row["source"], row["input_kind"]) != ("REPLAY", "VIDEO")
            or (asset.room_id, asset.camera_id) != (binding.room_id, binding.camera_id)
        ):
            raise Fault(40301)
        task = Task(**row, camera_id=asset.camera_id)
        if not asset.matches(task):
            raise Fault(40301)
        binding.check(task, self.testing)
        if not 1 <= count <= 20:
            raise ValueError("采样数须在 1 到 20 之间")
        path, view = self.prepare(ref)
        bound = BoundResource(resource, binding, ref, self.testing)
        run_test(
            runs,
            bound,
            catalog,
            task_id,
            self.manifest.modelVersion,
            self.samples(ref, path, view, count),
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--threads", type=int, choices=range(1, 9), default=2)
    parser.add_argument("--task", type=int, nargs="+", required=True)
    parser.add_argument("--samples", type=int, choices=range(1, 21), default=20)
    args = parser.parse_args()
    env = runtime_env(os.environ)
    worker = ReplayWorker(args.root, args.threads, testing=env["B_ENV"].lower() == "test")
    runs = TestRuns(
        MySQL(
            dict(
                host=env["B_DB_HOST"],
                port=int(env["B_DB_PORT"]),
                user=env["B_DB_USER"],
                password=env["B_DB_PASSWORD"],
                database="campus_monitor",
            ),
            int(env["B_IDEMPOTENCY_HOURS"]),
        )
    )
    with httpx.Client(
        base_url=env["B_RESOURCE_URL"],
        headers={"Authorization": "Bearer " + env["B_SERVICE_TOKEN"]},
        trust_env=False,
    ) as client:
        for task_id in args.task:
            catalog = Catalog.read(Path(env["B_CATALOG"])).media
            worker.run(runs, ResourceClient(client), catalog, task_id, count=args.samples)
            print(f"REPLAY {task_id} DONE")


if __name__ == "__main__":
    main()
