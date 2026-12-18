"""B-01 测试任务执行入口，由独立 worker 提供模型观测，HTTP 进程不执行推理。"""

from collections.abc import Iterable
from dataclasses import replace
from uuid import uuid4

from .application import Asset, Resources
from .domain import Fault, Sample, SeatSequence, Task
from .infrastructure.observations import TestRuns


def run_test(
    runs: TestRuns,
    resources: Resources,
    catalog: dict[str, Asset],
    task_id: int,
    model_version: str,
    samples: Iterable[Sample],
) -> None:
    row = runs.pending(task_id)
    asset = catalog.get(row["media_ref"])
    if not asset:
        raise Fault(40301)
    task = Task(**row, camera_id=asset.camera_id)
    if not asset.matches(task):
        raise Fault(40301)
    positions = resources.positions(task, str(uuid4()))
    photo = task.input_kind == "PHOTO"
    sequence = SeatSequence(positions, photo)
    session = runs.start(task_id, task, model_version)
    try:
        for sample in samples:
            if photo:
                sample = replace(
                    sample, number=0, frame_seq=0, media_ms=None, capture_time=asset.captured_at
                )
            seats = sequence.accept(sample)
            if seats is not None:
                runs.record(session, sample, seats)
            if photo:
                break
        if sequence.previous is None:
            raise ValueError("测试任务没有采样")
    except Exception:
        runs.finish(task_id, session, "FAILED")
        raise
    runs.finish(task_id, session, "DONE")
