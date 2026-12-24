"""A local, append-only replay overlay. The detector and the live publisher never write here."""

import json
import secrets
import sqlite3
import time
from contextlib import closing
from dataclasses import dataclass

from ..domain import Seat
from .review import opinion

POSITIVE = {"PERSON": "OCCUPIED", "ITEM": "RESERVED_BY_ITEM"}
STATES = {"AVAILABLE", "OCCUPIED", "RESERVED_BY_ITEM", "UNKNOWN"}
SCHEMA = """
CREATE TABLE IF NOT EXISTS review_event (
    revision INTEGER PRIMARY KEY AUTOINCREMENT,
    batch TEXT NOT NULL, ref TEXT NOT NULL, sample INTEGER NOT NULL,
    position TEXT NOT NULL, original TEXT NOT NULL,
    result TEXT CHECK(result IN ('OCCUPIED','RESERVED_BY_ITEM')),
    evidence TEXT NOT NULL, created TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS by_target ON review_event(batch, ref, sample, position, revision);
CREATE TABLE IF NOT EXISTS manual_review (
    revision INTEGER PRIMARY KEY REFERENCES review_event(revision),
    decision TEXT NOT NULL CHECK(decision IN ('AVAILABLE','OCCUPIED','RESERVED_BY_ITEM','UNKNOWN'))
);
CREATE VIEW IF NOT EXISTS review_history AS
    SELECT e.batch,e.ref,e.sample,e.position,e.revision,COALESCE(m.decision,e.result) AS result
    FROM review_event e LEFT JOIN manual_review m ON e.revision=m.revision;
"""


@dataclass(frozen=True)
class Proposal:
    target: tuple[str, int, str]
    revision: int
    state: str
    proof: str
    expires: float


class Journal:
    """A server-issued proposal fixes both the subject and proposed result for five minutes."""

    def __init__(self, path, batch):
        self.path, self.batch = path, batch
        self.pending = {}
        with closing(sqlite3.connect(path)) as db:
            db.executescript(SCHEMA)

    def latest(self):
        with closing(sqlite3.connect(self.path)) as db:
            return {
                (ref, n, p): (rev, result)
                for ref, n, p, rev, result in db.execute(
                    "SELECT ref, sample, position, revision, result FROM review_history "
                    "WHERE batch=? ORDER BY revision",
                    (self.batch,),
                )
            }

    def propose(self, target, seat, points, revision, *, manual=False):
        verdict = opinion(points)
        # A separate capability lets the person decide after inspecting the images.
        # A model suggestion alone must never authorize an arbitrary state.
        state = "MANUAL" if manual else POSITIVE.get(verdict)
        if (
            not state
            or state == seat.state
            or seat.reason
            in {"UNMAPPED", "NO_ANCHOR", "REGISTRATION_FAILED", "INFERENCE_FAILED", "MISSING"}
        ):
            return None
        focus = [p["number"] for p in points if p["target"]]
        indices = {p["number"] for p in points}
        if (
            focus != [target[1]]
            or len(indices) != len(points)
            or any(abs(n - target[1]) > 1 for n in indices)
        ):
            return None
        now = time.monotonic()
        self.pending = {k: v for k, v in self.pending.items() if v.expires > now}
        if len(self.pending) >= 100:
            self.pending.pop(next(iter(self.pending)))
        ticket = secrets.token_urlsafe(24)
        proof = json.dumps([(p["number"], p["hit"], p.get("score")) for p in points])
        self.pending[ticket] = Proposal(target, revision, state, proof, now + 300)
        return {"ticket": ticket, "state": state, "revision": revision}

    def change(self, target, original, revision, ticket, undo, *, decision=None):
        after, proof = None, "[]"
        if not undo:
            request = self.pending.get(ticket)
            if (
                not request
                or request.target != target
                or request.revision != revision
                or request.expires <= time.monotonic()
                or (request.state == "MANUAL") != (decision in STATES)
                or (decision is not None and decision not in STATES)
            ):
                raise ValueError("复核建议已失效，请重新查看证据")
            after, proof = (None if decision else request.state), request.proof
        where = (self.batch, *target)
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("BEGIN IMMEDIATE")
            last = db.execute(
                "SELECT revision, result FROM review_history WHERE batch=? AND ref=? AND sample=? "
                "AND position=? ORDER BY revision DESC LIMIT 1",
                where,
            ).fetchone() or (0, None)
            if last[0] != revision or undo != (last[1] is not None):
                raise ValueError("记录已变化，请重新读取后再操作")
            saved = db.execute(
                "INSERT INTO review_event(batch,ref,sample,position,original,result,evidence) "
                "VALUES (?,?,?,?,?,?,?)",
                (*where, original, after, proof),
            )
            if not undo and decision:
                db.execute(
                    "INSERT INTO manual_review(revision,decision) VALUES (?,?)",
                    (saved.lastrowid, decision),
                )
        self.pending.pop(ticket, None)


def effective(channels, latest):
    """Project only confirmed changes. Original observations remain available for comparison."""
    result = []
    active = []
    for c in channels:
        frames = []
        for f in c.frames:
            seats = f.seats.copy()
            for pos in f.seats:
                rev, state = latest.get((c.ref, f.number, pos), (0, None))
                if state:
                    seats[pos] = (
                        Seat("UNKNOWN", False, "MANUAL_UNKNOWN")
                        if state == "UNKNOWN"
                        else Seat(state, True)
                    )
                    row, col = c.positions[pos]
                    active.append(
                        dict(
                            ref=c.ref,
                            room=c.room,
                            position=pos,
                            number=f.number,
                            mediaMs=f.media_ms,
                            row=row,
                            col=col,
                            revision=rev,
                            original=f.seats[pos].state,
                            state=state,
                        )
                    )
            frames.append(f.model_copy(update={"seats": seats}))
        result.append(c.model_copy(update={"frames": frames}))
    return result, sorted(active, key=lambda a: -a["revision"])
