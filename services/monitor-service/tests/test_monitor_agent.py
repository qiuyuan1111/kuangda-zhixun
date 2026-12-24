"""Unit tests with synthetic observations. No external models, imagery or accounts."""

import asyncio
import json
from datetime import UTC, datetime
from threading import Lock
from types import SimpleNamespace

import httpx
import pytest
from pydantic import SecretStr

from monitor.agent.checks import diagnosis, patrol, time_checks
from monitor.agent.evidence import Channel, Frame
from monitor.agent.local import Assistant, Intent, local_app
from monitor.agent.planner import Planner
from monitor.agent.review import Reviewer, opinion
from monitor.domain import Seat

NOW = datetime(2026, 12, 20, tzinfo=UTC)


def room():
    return Channel(
        ref="sample-lane",
        version=1,
        room="private-room",
        positions={"pos-private": (1, 1), "waiting": (1, 2), "ambiguous": (1, 3)},
        frames=[
            Frame(
                number=n,
                media_ms=n * 30000,
                sequence=n * 750,
                observed_at=NOW,
                inference_ms=n + 1,
                seats={
                    "pos-private": Seat("UNKNOWN", False, "UNMAPPED"),
                    "waiting": Seat("OCCUPIED", True)
                    if n
                    else Seat("UNKNOWN", True, "AWAIT_CONFIRMATION"),
                    "ambiguous": Seat("UNKNOWN", False, "UNCERTAIN"),
                },
            )
            for n in range(20)
        ],
    )


def test_patrol_uses_media_time_distinct_positions_and_observed_latency():
    c = room()
    report = patrol([c])
    assert report["checked"] == report["expected"] == 20
    assert report["watch"] == report["mappedMissing"] == 1
    assert report["errors"] == 0
    assert report["rooms"][0]["recurring"] == 1
    assert report["rooms"][0]["p95"] == 19
    c.frames.pop(3)
    c.frames[5].sequence = 0
    c.frames[-1].inference_ms = 30000
    assert time_checks(c) == {"gaps": 1, "unordered": 1, "samples": 19, "p95": 30000, "slow": 1}
    assert patrol([c])["errors"] == 1


def test_unreadable_channel_has_no_invented_state_or_latency():
    c = room()
    c.frames.clear()
    c.failure = "INPUT_OR_INFERENCE_FAILED"
    entry = patrol([c])["rooms"][0]
    assert entry["gaps"] == 20 and entry["level"] == "error"
    assert entry["p95"] is None and entry["last"] is None


def test_diagnosis_separates_waiting_from_recurring_and_blocked():
    c = room()
    data = diagnosis(c, c.frames[0])
    assert data["counts"]["UNKNOWN"] == 3 and data["counts"]["AVAILABLE"] == 0
    assert {v["code"] for v in data["causes"]} == {"UNMAPPED", "AWAIT_CONFIRMATION", "UNCERTAIN"}
    assert not data["seats"][0]["canCheck"]
    assert data["seats"][1]["uncertain"] == 0 and data["seats"][2]["uncertain"] == 20
    assert data["timeline"][-1]["unknown"] == 2


@pytest.mark.parametrize(
    ("hits", "expected"),
    [
        (["NO_HIT", "NO_HIT", "NO_HIT"], "INSUFFICIENT"),
        (["PERSON", "AMBIGUOUS", "PERSON"], "INSUFFICIENT"),
        (["ITEM", "PERSON", "PERSON"], "CONFLICT"),
        (["PERSON", "PERSON"], "PERSON"),
        (["NO_HIT", "ITEM", "ITEM"], "ITEM"),
    ],
)
def test_review_requires_positive_repeated_evidence_at_focus(hits, expected):
    assert opinion([{"hit": hit, "target": i == 1} for i, hit in enumerate(hits)]) == expected


def test_review_boundaries_no_write_and_no_wrong_position(monkeypatch):
    c = room()
    original = c.model_dump()
    obj = SimpleNamespace(positions={"pos-private": None, "ambiguous": "key"})
    ev = SimpleNamespace(plan=SimpleNamespace(media={c.ref: obj}), views={})
    reviewer = Reviewer(ev, [c])
    monkeypatch.setattr(reviewer, "_point", lambda ref, pos, key, n: {"number": n, "hit": "ITEM"})
    with pytest.raises(ValueError, match="座位没有"):
        reviewer.run(c.ref, "pos-private", 0)
    for n, expected in ((0, [0, 1]), (10, [9, 10, 11]), (19, [18, 19])):
        data = reviewer.run(c.ref, "ambiguous", n)
        assert [p["number"] for p in data["points"]] == expected
        assert [p["number"] for p in data["points"] if p["target"]] == [n]
    assert c.model_dump() == original


def api_planner(handler):
    return Planner("openai", transport=httpx.MockTransport(handler), key=SecretStr("unit-test-only"))


def test_openai_must_choose_an_allowed_tool():
    c = room()

    def choose(req):
        assert str(req.url) == "https://api.openai.com/v1/responses"
        menu = [tool["name"] for tool in json.loads(req.content)["tools"]]
        assert "confirmation" in menu and "compare" not in menu
        call = {"type": "function_call", "name": "confirmation", "arguments": "{}"}
        return httpx.Response(200, json={"output": [call]})

    res = api_planner(choose).investigate([c], c.frames[0])
    assert res["source"] == "openai" and res["tool"] == "confirmation"
    assert res["focus"]["position"] == "waiting" and res["focus"]["number"] == 0
    assert "1 个在下一帧" in res["finding"]


@pytest.mark.parametrize(
    "name,args",
    [
        ("write", "{}"),
        ("layout", "null"),
        ("layout", '{"path":"/private"}'),
        ("layout", "bad"),
        (None, "{}"),
    ],
)
def test_invalid_model_reply_falls_back_to_local_evidence(name, args):
    def choose(req):
        call = {"type": "function_call", "name": name, "arguments": args}
        return httpx.Response(200, json={"output": [call]})

    res = api_planner(choose).investigate([room()])
    assert res["source"] == "rules" and res["fallback"]
    assert res["tool"] == "layout"


def test_default_planner_never_contacts_a_model():
    def unexpected(req):
        pytest.fail("no model should be called before startup")

    plan = Planner(transport=httpx.MockTransport(unexpected)).investigate([room()])
    assert plan["source"] == "rules" and not plan["fallback"]
    with pytest.raises(ValueError):
        Planner("unsupported")


def test_api_only_receives_integer_summary_and_cannot_override_observations():
    c = room()

    def call(req):
        body = json.loads(req.content)
        assert not body["store"] and body["parallel_tool_calls"] is False
        assert req.url.path == "/v1/responses"
        for label in (c.ref, c.room, "pos-private", "jpeg", "private-sample"):
            assert label not in req.content.decode()
        assert all(type(n) is int for n in json.loads(body["input"]).values())
        assert {t["name"] for t in body["tools"]} == {"adjacent", "compare"}
        return httpx.Response(
            200, json={"output": [{"type": "function_call", "name": "adjacent", "arguments": "{}"}]}
        )

    points = [{"target": True, "hit": "NO_HIT", "jpeg": "private-sample"}]
    plan = api_planner(call).investigate([c], c.frames[0], {"points": points})
    assert plan["source"] == "openai" and "不能证明空闲" in plan["finding"]


def test_api_failure_and_limit(monkeypatch):
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)
    c = room()
    controller = Assistant(SimpleNamespace(channels=[c]), None, Planner("openai"))
    assert controller.plan(Intent(action="patrol"), [c])["fallback"]
    controller.paid_calls = 30
    monkeypatch.setattr(controller.planner, "choose", lambda *_: pytest.fail("exceeded call budget"))
    assert controller.plan(Intent(action="patrol"), [c])["fallback"]


def test_single_operator_host_denies_cross_site_wrong_role_and_injected_fields(tmp_path):
    (tmp_path / "index.html").write_text("<html><head></head></html>")
    (tmp_path / "assets").mkdir()
    fake = SimpleNamespace(busy=Lock(), run=lambda i, control: {"mode": i.action})
    target = local_app(fake, tmp_path, 5406)

    async def check():
        url = "http://127.0.0.1:5406"
        api = "/local/b-agent"
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=target), base_url=url) as client:
            client.headers.update({"Origin": url, "x-demo-role": "MONITOR_ADMIN"})
            body = {"action": "open"}
            assert (await client.post(api, json=body)).status_code == 403
            assert (await client.get("/", headers={"Host": "outside.example"})).status_code == 403
            index = await client.get("/admin/monitor/agent")
            assert "b-monitor-workbench" in index.text
            assert (await client.post(api, json=body)).json() == {"mode": "open"}
            for h in (
                {"Origin": "https://outside.example"},
                {"x-demo-role": "STUDENT"},
                {"sec-fetch-site": "cross-site"},
            ):
                assert (await client.post(api, json=body, headers=h)).status_code == 403
            for extra in (
                {"number": 20},
                {"number": -1},
                {"number": "1"},
                {"videoPath": "private"},
                {"action": "publish"},
            ):
                assert (await client.post(api, json=body | extra)).status_code == 400
            assert (await client.post(api, json={"action": "patrol"})).json() == {"mode": "patrol"}
            with fake.busy:
                assert (await client.post(api, json={"action": "review"})).status_code == 429

    asyncio.run(check())
