"""Exercise the actual local API without sending evidence or paying for requests."""

import asyncio
import json
from datetime import UTC, datetime
from itertools import product
from types import SimpleNamespace

import httpx
import pytest

from monitor.agent import models, settings
from monitor.agent.evidence import Channel, Frame, Survey
from monitor.agent.local import Assistant, local_app
from monitor.agent.planner import Planner
from monitor.agent.settings import ACTIONS, LIMIT
from monitor.domain import Seat

URL = "http://127.0.0.1:5408"
API = "/local/b-agent"
KEY = "sk-" + "synthetic-unit-test"
TARGET = {"ref": "local-ref", "position": "private-seat", "number": 1}


def start(bits=(True, True, True), **values):
    return {
        "action": "start",
        "provider": "openai",
        "model": "gpt-5.4-mini",
        "features": dict(zip(ACTIONS, bits, strict=True)),
        **values,
    }


@pytest.fixture
def host(tmp_path, monkeypatch):
    frames = [
        Frame(
            number=n,
            media_ms=n * 30000,
            sequence=n * 750,
            observed_at=datetime.now(UTC),
            inference_ms=15,
            seats={"private-seat": Seat("UNKNOWN", False, "UNCERTAIN")},
        )
        for n in range(20)
    ]
    channel = Channel(
        ref="local-ref",
        room="private-room",
        version=1,
        positions={"private-seat": (1, 1)},
        frames=frames,
    )
    survey = Survey(fingerprint="demo", created=datetime.now(UTC), model="test", channels=[channel])
    evidence = SimpleNamespace(
        cache=tmp_path / "cache.json",
        worker=SimpleNamespace(root=tmp_path, checked=lambda _: None, file=lambda _: None),
    )
    assistant = Assistant(survey, evidence, Planner("rules"))
    points = [
        dict(number=n, hit="NO_HIT", before="UNKNOWN", target=n == 1, jpeg="private-picture")
        for n in range(3)
    ]
    monkeypatch.setattr(assistant.review, "run", lambda *_: dict(points=points, opinion="INSUFFICIENT"))
    (tmp_path / "index.html").write_text("<head></head>")
    (tmp_path / "assets").mkdir()
    app = local_app(assistant, tmp_path, 5408)
    state = SimpleNamespace(assistant=assistant, calls=[], status=200)

    state.base = "https://api.openai.com/v1"

    def upstream(req):
        assert str(req.url) == state.base + "/responses"
        assert req.headers["Authorization"] == "Bearer " + KEY
        data = json.loads(req.content)
        assert data["store"] is False and data["tool_choice"] == "required"
        assert all(t["strict"] for t in data["tools"])
        assert all(type(v) is int for v in json.loads(data["input"]).values())
        assert all(s not in req.content.decode() for s in ("private-", "local-ref", KEY))
        state.calls.append(json.loads(data["input"]))
        if state.status != 200:
            return httpx.Response(state.status, json={"error": KEY})
        call = {"type": "function_call", "name": data["tools"][0]["name"], "arguments": "{}"}
        return httpx.Response(200, json={"output": [call]})

    def factory(provider, model=None, transport=None, **kwargs):
        return Planner(provider, model, httpx.MockTransport(upstream), **kwargs)

    monkeypatch.setattr(settings, "Planner", factory)

    state.list_requests = 0
    state.list_response = {"data": [{"id": models.OPENAI_MODEL}]}

    def get_models(req):
        assert req.method == "GET" and str(req.url) == state.base + "/models"
        assert req.headers["Authorization"] == "Bearer " + KEY
        assert not req.content
        state.list_requests += 1
        return httpx.Response(state.status, json=state.list_response)

    monkeypatch.setattr(
        settings,
        "list_text_models",
        lambda key, _, **kw: models.list_text_models(key, httpx.MockTransport(get_models), **kw),
    )

    def client():
        return httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app),
            base_url=URL,
            headers={"Origin": URL, "X-Demo-Role": "MONITOR_ADMIN"},
        )

    state.client = client
    return state


async def post(client, command, expected=200):
    response = await client.post(API, json=command)
    assert KEY not in response.text and KEY not in str(response.headers)
    assert response.status_code == expected, response.text
    return response.json()


async def enter(client):
    page = await client.get("/admin/monitor/agent")
    assert page.status_code == 200 and KEY not in page.text
    return (await post(client, {"action": "open"}))["control"]


@pytest.mark.parametrize("bits", list(product((False, True), repeat=3)))
@pytest.mark.parametrize("provider", ["deepseek", "openai"])
def test_independent_ai_switches(host, bits, provider):
    host.base = models.BASE_URLS[provider]

    async def run():
        async with host.client() as c:
            assert not (await enter(c))["running"]
            config = start(
                bits,
                provider=provider,
                model=models.DEFAULTS[provider],
                **({"apiKey": KEY} if any(bits) else {}),
            )
            state = (await post(c, config))["control"]
            assert state["running"] and state["features"] == config["features"]
            assert state["hasKey"] == any(bits)
            assert host.calls == ([{"缺帧": 0}] if any(bits) else [])
            for action, enabled in zip(ACTIONS, bits, strict=True):
                count = len(host.calls)
                result = await post(c, dict(action=action, **TARGET))
                assert result["plan"]["source"] == (provider if enabled else "rules")
                assert result["control"]["remaining"] == LIMIT - count - int(enabled)
                assert len(host.calls) == count + int(enabled)
            assert not host.assistant.journal.latest()

    asyncio.run(run())


def test_secret_lifetime_reload_replacement_and_stop(host):
    async def run():
        async with host.client() as c, host.client() as other:
            await post(c, start(apiKey=KEY), 403)
            await enter(c)
            state = (await post(c, start(apiKey=KEY)))["control"]
            assert await enter(c) == state
            assert not (await enter(other))["hasKey"]
            await post(other, start(), 422)
            assert not (await post(c, start((False, True, False))))["control"]["features"]["patrol"]
            assert len(host.calls) == 1
            host.status = 401
            failure = await post(c, start(model="other", apiKey=KEY), 422)
            assert "认证失败" in failure["message"]
            current = await enter(c)
            assert current["hasKey"] and current["model"] == state["model"]
            host.status = 429
            result = await post(c, dict(action="diagnose", **TARGET))
            assert result["plan"]["fallback"] and result["plan"]["source"] == "rules"
            disabled = (await post(c, {"action": "stop"}))["control"]
            assert not disabled["running"] and not disabled["hasKey"]
            await post(c, start(), 422)
            await post(c, dict(action="diagnose", **TARGET))
            assert len(host.calls) == 3

    asyncio.run(run())


def test_bad_settings_and_process_call_limit(host):
    async def run():
        async with host.client() as c:
            await enter(c)
            await post(c, start(apiKey=KEY, url="https://example.invalid"), 400)
            await post(c, start((1, False, True), apiKey=KEY), 400)
            await post(c, start(apiKey=KEY, model=KEY), 422)
            await post(c, start(apiKey=KEY, provider="unsupported"), 400)
            await post(c, start(provider="unsupported"), 400)
            await post(c, start((False,) * 3, apiKey=KEY), 422)
            assert not host.calls
            host.assistant.paid_calls = LIMIT - 1
            assert (await post(c, start(apiKey=KEY)))["control"]["remaining"] == 0
            plan = (await post(c, dict(action="diagnose", **TARGET)))["plan"]
            assert plan["fallback"] and plan["source"] == "rules"
            await post(c, start(apiKey=KEY), 422)
            await post(c, start((False,) * 3))
            assert not (await enter(c))["hasKey"]
            assert len(host.calls) == 1

    asyncio.run(run())


def test_catalog_filters_only_model_ids_and_does_not_start_or_replace_session(host):
    async def run():
        async with host.client() as c, host.client() as other:
            query = {"action": "models", "apiKey": KEY}
            await post(c, query, 403)
            initial = await enter(c)
            assert initial["model"] == "deepseek-flash"
            catalog = (await post(c, {"action": "open"}))["modelCatalog"]
            assert catalog["default"] == initial["model"] and initial["model"] in catalog["presets"]
            assert initial["provider"] == "deepseek" and not catalog["shutdown"]
            assert (await post(c, {"action": "open"}))["openaiCatalog"]["shutdown"][
                "gpt-4.1-mini"
            ] == "2027-01-14"
            await post(c, dict(query, url="https://example.invalid"), 400)
            await post(c, {"action": "models"}, 422)
            await post(c, dict(query, apiKey="bad-key"), 422)
            assert not host.list_requests
            host.list_response = {
                "data": [
                    {"id": name, "owned_by": KEY}
                    for name in (
                        "gpt-5.4-mini",
                        "gpt-5.4-mini",
                        "gpt-6-luna",
                        "gpt-10-mini",
                        "gpt-4o-mini-tts",
                        "gpt-4o-realtime-preview",
                        "gpt-4o-audio-preview",
                        "gpt-image-2",
                        "text-embedding-3-small",
                        "ft:gpt-5.4:private",
                        KEY,
                        "gpt-5.4-" + KEY,
                        "<html>",
                        None,
                    )
                ]
                + [None, {}]
            }
            assert await post(c, query) == {"models": ["gpt-10-mini", "gpt-5.4-mini", "gpt-6-luna"]}
            assert await enter(c) == initial and not host.calls
            await post(c, {"action": "models"}, 422)
            running = (await post(c, start(apiKey=KEY)))["control"]
            await enter(other)
            await post(other, {"action": "models"}, 422)
            await post(c, {"action": "models"})
            assert host.list_requests == 2 and len(host.calls) == 1
            assert await enter(c) == running
            await post(c, {"action": "stop"})
            await post(c, {"action": "models"}, 422)

    asyncio.run(run())


@pytest.mark.parametrize(
    "status,code,tip",
    [
        (200, "", "格式异常"),
        (401, "", "认证失败"),
        (403, "", "无权读取"),
        (429, "insufficient_quota", "额度不足"),
        (429, "credit_balance_exhausted", "额度不足"),
        (429, "rate_limit_exceeded", "过于频繁"),
        (503, "", "稍后重试"),
    ],
)
def test_model_list_failure_does_not_leak_error_or_spend_calls(host, status, code, tip):
    async def run():
        async with host.client() as c:
            current = await enter(c)
            host.status = status
            host.list_response = {"error": {"code": code, "message": KEY}}
            failure = await post(c, {"action": "models", "apiKey": KEY}, 422)
            assert tip in failure["message"]
            assert await enter(c) == current and not host.calls

    asyncio.run(run())


def test_retirement_before_probe_and_missing_model_keep_running_configuration(host, monkeypatch):
    async def run():
        async with host.client() as c:
            await enter(c)
            previous = (await post(c, start(apiKey=KEY)))["control"]
            monkeypatch.setitem(models.SHUTDOWN, "gpt-retired", "2000-01-01")
            failure = await post(c, start(model="gpt-retired"), 422)
            assert "已停用" in failure["message"] and len(host.calls) == 1
            host.status = 404
            failure = await post(c, start(model="gpt-missing"), 422)
            assert "重新读取" in failure["message"] and len(host.calls) == 2
            active = await enter(c)
            assert active["model"] == previous["model"] and active["hasKey"]
            assert active["remaining"] == previous["remaining"] - 1

    asyncio.run(run())


@pytest.mark.parametrize("status", [200, 402])
def test_deepseek_one_call_and_key_isolation(host, status):
    host.assistant.limit = 1
    host.base = "https://api.deepseek.com"
    host.list_response = {"data": [{"id": "deepseek-flash"}, {"id": "gpt-5.4-mini"}]}

    async def run():
        async with host.client() as c:
            assert (await enter(c))["remaining"] == 1
            result = await post(c, dict(action="models", provider="deepseek", apiKey=KEY))
            assert result["models"] == ["deepseek-flash"]
            config = start(provider="deepseek", model="deepseek-flash", apiKey=KEY)
            host.status = status
            if status == 200:
                assert (await post(c, config))["control"]["remaining"] == 0
                result = await post(c, dict(action="patrol", **TARGET))
                assert result["plan"]["source"] == "rules"
                await post(c, dict(action="models", provider="openai"), 422)
                await post(c, start(model="deepseek-flash"), 422)
            else:
                assert "余额" in str(await post(c, config, 422))
            await post(c, config, 422)
            assert host.list_requests == 1
            assert host.calls == [{"缺帧": 0}]

    asyncio.run(run())
