"""本机运维探针只验证 B 自己的可用性，不替代业务冒烟。"""

from unittest.mock import MagicMock
from uuid import uuid4

import httpx
import pymysql
import pytest

from monitor import main

pytestmark = pytest.mark.anyio


@pytest.fixture
def probe(tmp_path, monkeypatch):
    catalog = tmp_path / "catalog.json"
    catalog.write_text('{"users": {}, "media": {}}')
    policy = tmp_path / "query.json"
    policy.write_text('{"clients": {}}')
    settings = {
        "ENV": "TEST",
        "JWKS_URL": "https://auth.invalid/jwks",
        "ISSUER": "issuer",
        "AUDIENCE": "monitor",
        "SERVICE_TOKEN": str(uuid4()),
        "DB_HOST": "db.invalid",
        "DB_USER": "offline",
        "DB_PASSWORD": str(uuid4()),
        "IDEMPOTENCY_HOURS": "24",
        "CATALOG": str(catalog),
        "QUERY_POLICY": str(policy),
    }
    monkeypatch.setenv("APP_ENV", "TEST")
    for key, value in settings.items():
        monkeypatch.setenv("B_" + key, value)
    connect = MagicMock()
    monkeypatch.setattr(pymysql, "connect", connect)

    async def get(host="127.0.0.1", headers=None):
        app = main.build()
        transport = httpx.ASGITransport(app=app, client=(host, 1234))
        async with (
            app.router.lifespan_context(app),
            httpx.AsyncClient(transport=transport, base_url="http://b") as client,
        ):
            response = await client.get("/health", headers=headers)
            assert response.json()["traceId"] == response.headers["X-Trace-Id"]
            assert response.json()["data"] is None
            return response.status_code, response.json()["code"]

    return get, connect


async def test_health_local_and_optional_query_policy(probe, monkeypatch):
    get, connect = probe
    assert await get() == (200, 0)
    monkeypatch.delenv("B_QUERY_POLICY")
    assert await get("::1") == (200, 0)
    assert connect.call_count == 2


async def test_health_rejects_remote_and_forwarded_requests_before_db(probe):
    get, connect = probe
    assert await get("192.0.2.8") == (403, 40301)
    for header in ("Forwarded", "X-Forwarded-For", "X-Real-IP"):
        assert await get(headers={header: "127.0.0.1"}) == (403, 40301)
    connect.assert_not_called()


@pytest.mark.parametrize("file", ["catalog.json", "query.json"])
async def test_health_reloads_local_files(probe, tmp_path, file):
    get, connect = probe
    (tmp_path / file).write_text("invalid")
    assert await get() == (503, 50301)
    connect.assert_not_called()


async def test_health_failed_database_and_recovery(probe, caplog):
    get, connect = probe
    connect.side_effect = pymysql.OperationalError(1045, "private-info")
    assert await get() == (503, 50301)
    connect.side_effect = None
    cursor = connect.return_value.__enter__.return_value.cursor.return_value.__enter__.return_value
    cursor.execute.side_effect = pymysql.ProgrammingError(1146, "private-info")
    assert await get() == (503, 50301)
    cursor.execute.side_effect = None
    assert await get() == (200, 0)
    assert "private-info" not in caplog.text
