"""用 SERVICE_B 身份调用 A 的 IF-A-01/02/03。"""

import re
from datetime import datetime
from time import monotonic
from urllib.parse import quote

import httpx

from ..domain import Fault, Task
from ..readback import Layout, ReadError, instant
from ..singleflight import SingleFlight


def _eligibility_instant(value: str) -> datetime:
    """仅兼容 IF-A-02 的 OffsetDateTime 整分表示，其余格式仍由 instant 校验。"""
    if not isinstance(value, str):
        raise Fault(50301)
    minute = re.fullmatch(
        r"([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2})(Z|[+-](?:[01][0-9]|2[0-3]):[0-5][0-9])",
        value,
    )
    if minute:
        value = f"{minute[1]}:00{minute[2]}"
    return instant(value)


class ResourceClient:
    def __init__(self, http: httpx.Client):
        self.http = http
        self._reads = SingleFlight()

    def _get(self, path, trace, deadline, **params):
        budget = deadline - monotonic()
        if budget <= 0:
            raise Fault(50301)
        response = self.http.get(
            "/api/v1/resource/rooms" + path,
            params=params,
            headers={"X-Trace-Id": trace},
            timeout=httpx.Timeout(budget, connect=min(0.2, budget)),
        )
        if response.status_code == 404:
            raise Fault(40401)
        response.raise_for_status()
        body = response.json()
        if type(body["code"]) is not int or body["code"] != 0 or not isinstance(body["data"], dict):
            raise Fault(50301)
        return body["data"]

    def _layout(self, room, trace, deadline, expected=None):
        if room in (".", ".."):
            raise Fault(40001)
        layout = self._get(f"/{quote(room, safe='')}/layout", trace, deadline)
        if (
            layout["roomId"] != room
            or type(layout["layoutVersion"]) is not int
            or layout["layoutVersion"] < 1
        ):
            raise Fault(50301)
        if expected is not None and layout["layoutVersion"] != expected:
            raise Fault(40901)
        seats = layout["seats"]
        ids = tuple(s["posId"] for s in seats)
        if (
            not ids
            or len(ids) != layout["capacity"]
            or len(set(ids)) != len(ids)
            or len({(s["row"], s["col"]) for s in seats}) != len(ids)
            or any(not isinstance(pos, str) or not pos.strip() or len(pos) > 64 for pos in ids)
            or any(
                not (1 <= s["row"] <= layout["gridRows"] and 1 <= s["col"] <= layout["gridCols"])
                or type(s["x"]) not in (int, float)
                or type(s["y"]) not in (int, float)
                for s in seats
            )
        ):
            raise Fault(50301)
        return Layout(layout["layoutVersion"], ids)

    def current_layout(self, room, trace, now, slot) -> Layout:
        """在查 B 当前帧之前，通过 IF-A-02/03 核实同一教室的当期资格与在用布局。"""
        if room in (".", ".."):
            raise Fault(40001)
        deadline = monotonic() + 2
        date = now.date().isoformat()
        try:
            scope = (room, date, slot)
            data = self._reads.read(
                ("eligibility", *scope),
                lambda: self._get(
                    f"/{quote(room, safe='')}/eligibility", trace, deadline, date=date, slot=slot
                ),
                timeout=deadline - monotonic(),
            )
            if (data["roomId"], data["date"], data["slot"]) != (room, date, slot):
                raise Fault(50301)
            if data["reason"] == "SOURCE_UNAVAILABLE":
                raise Fault(50301)
            if data["eligibility"] == "UNAVAILABLE":
                raise Fault(40302)
            if data["eligibility"] != "AVAILABLE" or data["reason"] is not None:
                raise Fault(50301)
            start = _eligibility_instant(data["validFrom"])
            end = _eligibility_instant(data["validTo"])
            if not start <= now < end:
                raise Fault(40302)
            return self._reads.read(
                ("layout", *scope),
                lambda: self._layout(room, trace, deadline),
                timeout=deadline - monotonic(),
            )
        except (ReadError, httpx.HTTPError, ValueError, KeyError, TypeError, AttributeError) as exc:
            raise Fault(50301) from exc

    def positions(self, task: Task, trace: str) -> tuple[str, ...]:
        deadline = monotonic() + 2

        try:
            page, version = 1, None
            failures = []
            while True:
                data = self._get(
                    "",
                    trace,
                    deadline,
                    date=task.date.isoformat(),
                    slot=task.slot,
                    page=page,
                    pageSize=100,
                )
                if page == 1:
                    version = data["snapshotVersion"]
                if not version or version != data["snapshotVersion"] or data["page"] != page:
                    raise Fault(50301)
                failures.extend(data["unavailableScopes"])
                room = next((r for r in data["items"] if r["roomId"] == task.room_id), None)
                if room:
                    break
                if page * data["pageSize"] >= data["total"]:
                    raise Fault(50301 if failures else 40302)
                if not data["items"]:
                    raise Fault(50301)
                page += 1

            if room["reason"] == "SOURCE_UNAVAILABLE" or any(
                scope["buildingId"] == room["buildingId"]
                and scope["venueCategory"] == room["venueCategory"]
                and scope["date"] == task.date.isoformat()
                and int(task.slot[1:]) in map(int, scope["periodPair"].split("-"))
                for scope in failures
            ):
                raise Fault(50301)
            if room["eligibility"] == "UNAVAILABLE" or room["temporarilyClosed"] is True:
                raise Fault(40302)
            if (
                room["eligibility"] != "AVAILABLE"
                or room["reason"] is not None
                or room["temporarilyClosed"] is not False
            ):
                raise Fault(50301)
            return self._layout(task.room_id, trace, deadline, task.layout_version).positions
        except (httpx.HTTPError, ValueError, KeyError, TypeError, AttributeError) as exc:
            raise Fault(50301) from exc
