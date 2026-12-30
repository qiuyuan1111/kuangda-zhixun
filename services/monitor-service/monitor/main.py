"""用 uvicorn monitor.main:build --factory --port 8082 启动。"""

import logging
import os
from contextlib import asynccontextmanager
from datetime import datetime
from pathlib import Path

import httpx
from fastapi import Request
from jwt import PyJWKClient

from .api import create_app
from .application import Submit
from .config import runtime_env
from .domain import Fault
from .health import health_router
from .http_response import respond
from .infrastructure.access import AdminAccess, Catalog
from .infrastructure.mysql import MySQL, ReadPool
from .infrastructure.query_access import CAMPUS, QueryAccess, QueryPolicy
from .infrastructure.resource import ResourceClient
from .readback import FrameReader, read_router


def build():
    env = runtime_env(os.environ)
    keys = PyJWKClient(env["B_JWKS_URL"], timeout=2)
    access = AdminAccess(
        keys,
        env["B_ISSUER"],
        env["B_AUDIENCE"],
        Path(env["B_CATALOG"]),
    )
    db = MySQL(
        dict(
            host=env["B_DB_HOST"],
            port=int(env["B_DB_PORT"]),
            user=env["B_DB_USER"],
            password=env["B_DB_PASSWORD"],
            database="campus_monitor",
        ),
        int(env["B_IDEMPOTENCY_HOURS"]),
    )
    reads = ReadPool(db)
    client = httpx.Client(
        base_url=env["B_RESOURCE_URL"],
        headers={"Authorization": "Bearer " + env["B_SERVICE_TOKEN"]},
        trust_env=False,
    )

    @asynccontextmanager
    async def lifespan(app):
        try:
            with client:
                yield
        finally:
            reads.close()

    logging.getLogger("monitor").setLevel(logging.INFO)
    resources = ResourceClient(client)
    policy = env.get("B_QUERY_POLICY")
    authorize = QueryAccess(keys, env["B_ISSUER"], env["B_SERVICE_AUDIENCE"], policy)

    def clock():
        return datetime.now(CAMPUS)

    def active(room, trace):
        now = clock()
        slot = QueryPolicy.read(policy).slot(now)
        return resources.current_layout(room, trace, now, slot)

    app = create_app(Submit(db, resources), access, env["B_ENV"], lifespan=lifespan)
    app.include_router(health_router(reads, authorize, clock))
    app.include_router(read_router(FrameReader(reads), authorize, active, clock=clock))

    @app.get("/health", include_in_schema=False)
    def health(request: Request):
        """仅供本机运维直连。远端服务可达性由业务冒烟单独检查。"""
        if (
            not request.client
            or request.client.host not in {"127.0.0.1", "::1"}
            or any(h in request.headers for h in ("forwarded", "x-forwarded-for", "x-real-ip"))
        ):
            raise Fault(40301)
        Catalog.read(access.catalog)
        if policy:
            QueryPolicy.read(policy)
        db.check_ready()
        return respond(request, 0)

    return app
