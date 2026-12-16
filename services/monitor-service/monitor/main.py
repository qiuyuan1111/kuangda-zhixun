"""用 uvicorn monitor.main:build --factory --port 8082 启动。"""

import logging
import os
from contextlib import asynccontextmanager
from pathlib import Path

import httpx
from jwt import PyJWKClient

from .api import create_app
from .application import Submit
from .infrastructure.access import AdminAccess
from .infrastructure.mysql import MySQL
from .infrastructure.resource import ResourceClient


def build():
    env = os.environ
    access = AdminAccess(
        PyJWKClient(env["B_JWKS_URL"], timeout=2),
        env["B_ISSUER"],
        env["B_AUDIENCE"],
        Path(env["B_CATALOG"]),
    )
    db = MySQL(
        dict(
            host=env["B_DB_HOST"],
            port=int(env.get("B_DB_PORT", "3306")),
            user=env["B_DB_USER"],
            password=env["B_DB_PASSWORD"],
            database="campus_monitor",
        ),
        int(env["B_IDEMPOTENCY_HOURS"]),
    )
    client = httpx.Client(
        base_url=env["B_RESOURCE_URL"],
        headers={"Authorization": "Bearer " + env["B_SERVICE_TOKEN"]},
        trust_env=False,
    )

    @asynccontextmanager
    async def lifespan(app):
        with client:
            yield

    logging.getLogger("monitor").setLevel(logging.INFO)
    return create_app(Submit(db, ResourceClient(client)), access, env["B_ENV"], lifespan=lifespan)
