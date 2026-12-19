from datetime import UTC
from pathlib import Path
from uuid import uuid4

import httpx
import pytest
import yaml

from monitor.application import Asset, Principal
from monitor.infrastructure.resource import ResourceClient

ROOT = Path(__file__).resolve().parents[3]


@pytest.fixture(scope="session")
def contract():
    return yaml.safe_load((ROOT / "contracts/openapi/module-b.yaml").read_text(encoding="utf-8-sig"))


@pytest.fixture
def examples(contract):
    operation = contract["paths"]["/api/v1/monitor/tasks"]["post"]
    return {
        k: v["value"].copy()
        for k, v in operation["requestBody"]["content"]["application/json"]["examples"].items()
    }


@pytest.fixture
def actor():
    from datetime import datetime

    return Principal(
        str(uuid4()),
        {
            "media_demo_01": Asset("B3-B101", "VIDEO", "REPLAY", "CAM-01"),
            "other": Asset("B3-B101", "VIDEO", "REPLAY", "CAM-01"),
            "photo_demo_01": Asset(
                "B3-B101", "PHOTO", "REPLAY", captured_at=datetime(2023, 1, 1, tzinfo=UTC)
            ),
            "series_demo_01": Asset("B3-B101", "SEQUENCE", "SIMULATED", "CAM-01"),
        },
    )


@pytest.fixture
def headers():
    return {"Authorization": "Bearer " + str(uuid4()), "Idempotency-Key": str(uuid4())}


@pytest.fixture
def upstream():
    return {
        "items": [
            {
                "roomId": "B3-B101",
                "buildingId": "B3",
                "venueCategory": "普通教室",
                "eligibility": "AVAILABLE",
                "reason": None,
                "temporarilyClosed": False,
            }
        ],
        "unavailableScopes": [],
        "page": 1,
        "pageSize": 100,
        "total": 1,
        "snapshotVersion": "v1",
    }


@pytest.fixture
def layout():
    return {
        "roomId": "B3-B101",
        "layoutVersion": 3,
        "gridRows": 1,
        "gridCols": 4,
        "capacity": 4,
        "seats": [dict(posId=f"P{i}", row=1, col=i, x=i / 5, y=0.5) for i in range(1, 5)],
    }


@pytest.fixture
def resources(upstream, layout):
    def handle(req: httpx.Request):
        assert req.headers["X-Trace-Id"]
        if req.url.path == "/api/v1/resource/rooms":
            assert req.url.params["date"] == "2026-12-16" and req.url.params["slot"] == "S3"
            data = upstream
        else:
            assert (
                req.url.path == "/api/v1/resource/rooms/B3-B101/layout"
                and "version" not in req.url.params
            )
            data = layout
        return httpx.Response(
            200, json={"code": 0, "message": "ok", "traceId": req.headers["X-Trace-Id"], "data": data}
        )

    with httpx.Client(base_url="https://a.invalid", transport=httpx.MockTransport(handle)) as client:
        yield ResourceClient(client)


@pytest.fixture
def anyio_backend():
    return "asyncio"


@pytest.fixture
def api_for(actor, resources):
    from monitor.api import create_app
    from monitor.application import Submit

    def build(store):
        app = create_app(Submit(store, resources), lambda token: actor, "TEST")
        return httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test")

    return build
