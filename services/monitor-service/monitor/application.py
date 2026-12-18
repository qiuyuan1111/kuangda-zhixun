"""IF-B-05 用例。外部资格核验在数据库写事务之前完成。"""

import hashlib
import json
from dataclasses import asdict, dataclass
from datetime import datetime
from typing import Protocol

from .domain import Fault, Task


@dataclass(frozen=True)
class Asset:
    room_id: str
    input_kind: str
    source: str
    camera_id: str | None = None
    captured_at: datetime | None = None

    def matches(self, task: Task) -> bool:
        return (self.room_id, self.input_kind, self.source, self.camera_id) == (
            task.room_id,
            task.input_kind,
            task.source,
            task.camera_id,
        ) and (
            task.input_kind != "PHOTO"
            or (self.captured_at is not None and self.captured_at.utcoffset() is not None)
        )


@dataclass(frozen=True)
class Principal:
    subject: str
    media: dict[str, Asset]

    def authorize(self, task: Task) -> None:
        asset = self.media.get(task.media_ref)
        if not asset or not asset.matches(task):
            raise Fault(40301)


@dataclass(frozen=True)
class Submission:
    caller: str
    key: str
    digest: bytes


class TaskStore(Protocol):
    def replay(self, submission: Submission) -> dict | None: ...
    def create(self, submission: Submission, task: Task) -> dict: ...


class Resources(Protocol):
    def positions(self, task: Task, trace: str) -> tuple[str, ...]: ...


@dataclass
class Submit:
    store: TaskStore
    resources: Resources

    def __call__(self, actor: Principal, task: Task, key: str, trace: str) -> dict:
        actor.authorize(task)
        canonical = json.dumps(asdict(task), default=str, sort_keys=True, separators=(",", ":"))
        submission = Submission(actor.subject, key, hashlib.sha256(canonical.encode()).digest())
        previous = self.store.replay(submission)
        if previous is not None:
            return previous
        self.resources.positions(task, trace)
        return self.store.create(submission, task)
