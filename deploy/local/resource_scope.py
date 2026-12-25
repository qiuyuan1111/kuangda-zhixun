"""Read the complete IF-A-01 result before matching any fixed cameras."""
from uuid import uuid4


class ChangedSnapshot(ValueError):
    pass


def catalog(http, date, slot="S3"):
    """Reject a mixed result if A publishes a notice between requests."""
    for attempt in range(3):
        try:
            return _snapshot(http, date, slot)
        except ChangedSnapshot:
            if attempt == 2:
                raise


def _snapshot(http, date, slot):
    rooms = {}
    version = None
    trace = str(uuid4())
    for page in range(1, 51):
        res = http.get("/api/v1/resource/rooms",
                       params=dict(date=date, slot=slot, page=page, pageSize=100),
                       headers={"X-Trace-Id": trace})
        res.raise_for_status()
        body = res.json()
        if body.get("code") != 0:
            raise ValueError("IF-A-01 failed")
        data = body["data"]
        size = data["pageSize"]
        current = (data["snapshotVersion"], data["total"], size)
        if not current[0] or not (1 <= size <= 100) or data["page"] != page:
            raise ValueError("Invalid IF-A-01 metadata")
        if version is not None and version != current:
            raise ChangedSnapshot("A changed during pagination")
        version = current
        if len(data["items"]) != min(size, data["total"] - len(rooms)):
            raise ValueError("Incomplete IF-A-01 page")
        for item in data["items"]:
            room = item["roomId"]
            if not room or room in rooms:
                raise ValueError("Duplicate or missing room in IF-A-01")
            rooms[room] = item
        if len(rooms) == data["total"]:
            return rooms
    raise ValueError("IF-A-01 page limit exceeded")


def opened(rooms):
    return {key for key, row in rooms.items()
            if row["eligibility"] == "AVAILABLE" and row["temporarilyClosed"] is False}
