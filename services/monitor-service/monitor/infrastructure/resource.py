"""用 SERVICE_B 身份调用 A 的 IF-A-01 / IF-A-03。"""

from time import monotonic
from urllib.parse import quote

import httpx

from ..domain import Fault, Task


class ResourceClient:
    def __init__(self, http: httpx.Client):
        self.http = http

    def positions(self, task: Task, trace: str) -> tuple[str, ...]:
        deadline = monotonic() + 2

        def get(path, **params):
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
            if body["code"] != 0 or not isinstance(body["data"], dict):
                raise Fault(50301)
            return body["data"]

        try:
            page, version = 1, None
            failures = []
            while True:
                data = get("", date=task.date.isoformat(), slot=task.slot, page=page, pageSize=100)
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
            if task.room_id in (".", ".."):
                raise Fault(40001)
            layout = get(f"/{quote(task.room_id, safe='')}/layout")
            if layout["roomId"] != task.room_id or type(layout["layoutVersion"]) is not int:
                raise Fault(50301)
            if layout["layoutVersion"] != task.layout_version:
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
            return ids
        except (httpx.HTTPError, ValueError, KeyError, TypeError, AttributeError) as exc:
            raise Fault(50301) from exc
