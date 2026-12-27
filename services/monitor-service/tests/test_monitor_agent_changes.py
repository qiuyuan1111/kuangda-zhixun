"""Regression tests for the isolated replay assistant."""

from datetime import UTC, datetime
from types import SimpleNamespace

import pytest

from monitor.agent.corrections import Journal, effective
from monitor.agent.evidence import Channel, Frame, Survey
from monitor.agent.local import Assistant, Intent
from monitor.agent.planner import Planner
from monitor.agent.regions import read_chart, regions
from monitor.domain import Seat

SEAT = Seat("UNKNOWN", False, "UNCERTAIN")
TARGET = ("demo", 10, "A")
POINTS = [dict(number=i, hit="PERSON", target=i == 10, before="UNKNOWN") for i in (9, 10, 11)]


def demo():
    frames = [
        Frame(
            number=n,
            media_ms=n * 30000,
            sequence=n * 750,
            observed_at=datetime.now(UTC),
            inference_ms=1,
            seats={"A": Seat("OCCUPIED", True) if n < 6 else SEAT},
        )
        for n in range(20)
    ]
    return Channel(ref="demo", room="unit", version=1, positions={"A": (2, 3)}, frames=frames)


def test_confirm_reload_and_undo(tmp_path):
    path = tmp_path / "records.db"
    journal = Journal(path, "one")
    token = journal.propose(TARGET, SEAT, POINTS, 0)["ticket"]
    with pytest.raises(ValueError):
        journal.change(("demo", 11, "A"), "UNKNOWN", 0, token, False)
    journal.change(TARGET, "UNKNOWN", 0, token, False)
    shown, changes = effective([demo()], Journal(path, "one").latest())
    assert shown[0].frames[10].seats["A"].state == "OCCUPIED"
    assert shown[0].frames[9].seats["A"] == SEAT and len(changes) == 1
    assert Journal(path, "other").latest() == {}
    with pytest.raises(ValueError):
        journal.change(TARGET, "UNKNOWN", 0, token, False)
    with pytest.raises(ValueError):
        journal.change(TARGET, "UNKNOWN", 0, "", True)
    journal.change(TARGET, "UNKNOWN", changes[0]["revision"], "", True)
    shown, changes = effective([demo()], journal.latest())
    assert not changes and shown[0].frames[10].seats["A"] == SEAT
    with pytest.raises(ValueError):
        journal.change(TARGET, "UNKNOWN", 2, "", True)


def test_proposal_bounds_expiry_and_conflict(tmp_path, monkeypatch):
    journal = Journal(tmp_path / "db", "v1")
    for hit in ("NO_HIT", "ITEM", "AMBIGUOUS"):
        assert not journal.propose(TARGET, SEAT, [POINTS[0], dict(POINTS[1], hit=hit), POINTS[2]], 0)
    assert not journal.propose(TARGET, Seat("OCCUPIED", True), POINTS, 0)
    assert not journal.propose(TARGET, Seat("UNKNOWN", False, "UNMAPPED"), POINTS, 0)
    assert not journal.propose(TARGET, SEAT, [*POINTS, POINTS[0]], 0)
    assert not journal.propose(TARGET, SEAT, [POINTS[1], dict(POINTS[0], number=3)], 0)
    assert not journal.propose(("demo", 11, "A"), SEAT, POINTS, 0)
    for _ in range(101):
        token = journal.propose(TARGET, SEAT, [dict(p, hit="ITEM") for p in POINTS], 0)
        assert token["state"] == "RESERVED_BY_ITEM"
    assert len(journal.pending) == 100
    monkeypatch.setattr("monitor.agent.corrections.time.monotonic", lambda: float("inf"))
    with pytest.raises(ValueError):
        journal.change(TARGET, "UNKNOWN", 0, token["ticket"], False)
    assert journal.latest() == {}


def test_parallel_confirmation_one_winner(tmp_path):
    j1 = Journal(tmp_path / "db", "same")
    j2 = Journal(tmp_path / "db", "same")
    p1, p2 = [j.propose(TARGET, SEAT, POINTS, 0) for j in (j1, j2)]
    j1.change(TARGET, "UNKNOWN", 0, p1["ticket"], False)
    with pytest.raises(ValueError):
        j2.change(TARGET, "UNKNOWN", 0, p2["ticket"], False)
    assert j2.latest()[TARGET] == (1, "OCCUPIED")


def test_patrol_reads_only_admin_changes_effective_counts(tmp_path, monkeypatch):
    survey = Survey(fingerprint="test", created=datetime.now(UTC), model="test", channels=[demo()])
    env = SimpleNamespace(
        cache=tmp_path / "sample.json",
        worker=SimpleNamespace(root=tmp_path, checked=lambda x: None, file=lambda x: None),
    )
    a = Assistant(survey, env, Planner("rules"))
    monkeypatch.setattr(a.review, "run", lambda ref, pos, n: {"opinion": "PERSON", "points": POINTS})
    target = {"ref": "demo", "number": 10, "position": "A"}

    def run(action, **kw):
        return a.run(Intent(action=action, **target, **kw))

    report = run("patrol")
    assert report["plan"]["tool"] == "transition" and report["plan"]["hits"] == ["PERSON"] * 3
    assert report["plan"]["focus"]["number"] == 10
    assert not run("open")["survey"]["changes"]
    assert run("diagnose")["plan"]["tool"] == "uncertain"
    suggestion = run("review")["review"]["proposal"]
    assert run("frame")["counts"]["UNKNOWN"] == 1
    result = run("confirm", ticket=suggestion["ticket"])
    change = result["survey"]["changes"][0]
    assert run("frame")["counts"]["OCCUPIED"] == 1
    assert "proposal" not in run("review")["review"]
    assert survey.channels[0].frames[10].seats["A"] == SEAT
    run("undo", revision=change["revision"])
    assert run("frame")["counts"]["UNKNOWN"] == 1

    def fail(*args):
        raise OSError()

    monkeypatch.setattr(a.review, "run", fail)
    assert "失败" in run("patrol")["plan"]["execution"]
    env.worker.checked = fail
    assert run("patrol")["plan"]["focus"] is None


def test_regions_require_a_matching_chart():
    np = pytest.importorskip("numpy")
    header = "教室,测试布局版本,面向讲台排号,面向讲台列号,B标定位置\n"
    raw = header + "".join(f"room,1,1,{n},k{n}\n" for n in range(4))
    chart = read_chart(raw.encode())
    assert not read_chart(b"")
    with pytest.raises(ValueError):
        read_chart((raw + "room,1,1,0,k0\n").encode())
    coords = np.array([[100, 100], [200, 100], [300, 100], [400, 100]], dtype=float)
    patches = np.repeat(coords[:, None, :], 1200, axis=1)
    patches[:, 0, :] -= 2
    patches[:, 1, :] += 2
    view = SimpleNamespace(
        keys=tuple(f"k{n}" for n in range(4)),
        located=np.array([1, 1, 1, 0], bool),
        data=dict(
            anchors=coords.copy(),
            rows=np.arange(4),
            centers=coords,
            indices=np.arange(4),
            patch_map=patches,
            width=np.ones(4),
        ),
    )
    src = SimpleNamespace(room_id="room", layout_version=1)
    c = SimpleNamespace(version=1, positions={str(n): (1, n) for n in range(4)})
    b = SimpleNamespace(positions={"0": "k0", "1": "k1", "2": "k2", "3": None})

    def match():
        return regions(c, src, b, chart, view)

    view.data["anchors"][3] = [-1, -1]
    view.data["rows"][3] = -1
    assert not match()
    view.data["rows"][3] = 3
    b.positions["0"] = "k1"
    assert not match()
    b.positions["0"] = "k0"
    view.data["anchors"][0, 0] += 3
    assert not match()
    view.data["anchors"][0, 0] -= 3
    assert match() == {"3": "k3"}
    assert np.array_equal(view.data["anchors"][3], [400, 100])


@pytest.mark.parametrize("chosen", ["AVAILABLE", "OCCUPIED", "RESERVED_BY_ITEM", "UNKNOWN"])
def test_manual_after_no_hit(tmp_path, monkeypatch, chosen):
    survey = Survey(fingerprint="test", created=datetime.now(UTC), model="test", channels=[demo()])
    env = SimpleNamespace(
        cache=tmp_path / "sample.json", worker=SimpleNamespace(root=tmp_path, file=lambda x: None)
    )
    a = Assistant(survey, env, Planner("rules"))
    points = [dict(p, hit="NO_HIT") for p in POINTS]
    monkeypatch.setattr(a.review, "run", lambda *a: {"opinion": "INSUFFICIENT", "points": points})

    def run(action, **params):
        return a.run(Intent(action=action, ref="demo", position="A", number=10, **params))

    review = run("review")["review"]
    assert review["proposal"] is None
    credential = review["manual"]
    assert not run("open")["survey"]["changes"]
    for action, extra in (("confirm", {}), ("confirm", {"decision": chosen}), ("manual", {})):
        with pytest.raises(ValueError):
            run(action, **extra, **credential)
    record = run("manual", decision=chosen, **credential)["survey"]["changes"][0]
    assert record["state"] == chosen
    assert run("frame")["counts"][chosen] == 1
    assert run("review")["review"]["confirmed"] == chosen
    assert a.channels["demo"].frames[10].seats["A"] == SEAT
    with pytest.raises(ValueError):
        run("manual", decision=chosen, **credential)
    previous = run("undo", revision=record["revision"])
    assert not previous["survey"]["changes"] and run("frame")["counts"]["UNKNOWN"] == 1


def test_permissions_do_not_cross_between_proposals_and_manual_choices(tmp_path):
    db = Journal(tmp_path / "db", "manual")
    automated = db.propose(TARGET, SEAT, POINTS, 0)
    with pytest.raises(ValueError):
        db.change(TARGET, "UNKNOWN", 0, automated["ticket"], False, decision="AVAILABLE")
    with pytest.raises(ValueError):
        db.change(TARGET, "UNKNOWN", 0, automated["ticket"], False, decision="other")
    assert not db.latest()
    assert not db.propose(TARGET, Seat("UNKNOWN", False, "UNMAPPED"), POINTS, 0, manual=True)
    permitted = db.propose(TARGET, SEAT, POINTS, 0, manual=True)
    with pytest.raises(ValueError):
        db.change(("demo", 9, "A"), "UNKNOWN", 0, permitted["ticket"], False, decision="AVAILABLE")
    db.change(TARGET, "UNKNOWN", 0, permitted["ticket"], False, decision="RESERVED_BY_ITEM")
    assert Journal(tmp_path / "db", "manual").latest()[TARGET] == (1, "RESERVED_BY_ITEM")
    with pytest.raises(ValueError):
        db.change(TARGET, "UNKNOWN", 0, automated["ticket"], False)
