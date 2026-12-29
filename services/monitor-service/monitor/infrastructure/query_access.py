"""IF-B-02/03 的服务身份、对象授权与校园节次。"""

import re
from datetime import datetime, time, timedelta, timezone
from pathlib import Path
from typing import Literal

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, ValidationError

from ..domain import Fault
from ..readback import Window
from .access import verify_token

CAMPUS = timezone(timedelta(hours=8))


class HistoryGrant(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    scope: str = Field(min_length=1)
    roomId: str = Field(min_length=1, max_length=64)
    start: AwareDatetime
    end: AwareDatetime
    ticketId: str | None = None

    def allows(self, room: str, window: Window, scopes: set[str]) -> bool:
        return (
            self.roomId == room
            and self.scope in scopes
            and self.start <= window.start < self.end
            and (window.end is None or window.end <= self.end)
        )


class ClientGrant(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    principal: Literal["SERVICE_C", "SERVICE_D", "SERVICE_E"]
    health: dict[str, str] = Field(default_factory=dict)
    latest: dict[str, str] = Field(default_factory=dict)
    history: list[HistoryGrant] = Field(default_factory=list)


class QueryPolicy(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    clients: dict[str, ClientGrant]
    slots: dict[str, tuple[time, time]] = Field(default_factory=dict)

    @classmethod
    def read(cls, path):
        if not path:
            raise Fault(50301)
        try:
            return cls.model_validate_json(Path(path).read_bytes())
        except (OSError, ValidationError) as exc:
            raise Fault(50301) from exc

    def slot(self, now: datetime) -> str:
        if not self.slots:
            raise Fault(50301)
        active = []
        for slot, (start, end) in self.slots.items():
            if not re.fullmatch(r"S([1-9]|1[0-2])", slot) or start.tzinfo or end.tzinfo or start >= end:
                raise Fault(50301)
            if start <= now.time() < end:
                active.append(slot)
        if len(active) != 1:
            raise Fault(50301 if active else 40302)
        return active[0]


class QueryAccess:
    def __init__(self, keys, issuer, audience, path):
        self.keys = keys
        self.issuer = issuer
        self.audience = audience
        self.path = path

    def _grant(self, token: str) -> tuple[ClientGrant, set[str]]:
        claims = verify_token(self.keys, self.issuer, self.audience, token)
        client = claims.get("clientId")
        if claims.get("tokenType") != "SERVICE" or not isinstance(client, str) or not client.strip():
            raise Fault(40301)
        raw = claims.get("scope")
        if isinstance(raw, str):
            raw = raw.split()
        if (
            not isinstance(raw, list)
            or not raw
            or not all(isinstance(s, str) and s.strip() for s in raw)
        ):
            raise Fault(40301)
        grant = QueryPolicy.read(self.path).clients.get(client)
        if not grant:
            raise Fault(40301)
        return grant, set(raw)

    def health_rooms(self, token: str, room: str | None) -> tuple[str, ...]:
        grant, scopes = self._grant(token)
        if grant.principal != "SERVICE_E":
            raise Fault(40301)
        allowed = tuple(
            r for r, scope in grant.health.items() if scope in scopes and (room is None or r == room)
        )
        if not allowed:
            raise Fault(40301)
        return allowed

    def __call__(self, token: str, room: str, window: Window | None) -> str:
        grant, scopes = self._grant(token)
        if window is None:
            allowed = grant.latest.get(room) in scopes
        else:
            allowed = any(
                g.allows(room, window, scopes)
                and (grant.principal != "SERVICE_E" or (g.ticketId or "").strip())
                for g in grant.history
            )
        if not allowed:
            raise Fault(40301)
        return grant.principal
