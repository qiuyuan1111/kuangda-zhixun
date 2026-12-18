import json
from datetime import UTC, datetime
from types import SimpleNamespace
from unittest.mock import Mock
from uuid import uuid4

import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa

from monitor.domain import Fault
from monitor.infrastructure.access import AdminAccess


def test_signed_identity_and_revoked_scope(tmp_path):
    private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    keys = Mock()
    keys.get_signing_key.return_value = SimpleNamespace(key=private.public_key())
    path = tmp_path / "catalog.local"
    catalog = {
        "users": {"u": {"authVersion": 2, "mediaRefs": ["video"]}},
        "media": {
            "video": {"room_id": "B3", "source": "REPLAY", "input_kind": "VIDEO", "camera_id": "CAM-01"}
        },
    }
    path.write_text(json.dumps(catalog), encoding="utf-8")
    authenticate = AdminAccess(keys, "issuer", "monitor", path)
    now = int(datetime.now(UTC).timestamp())
    body = dict(
        iss="issuer",
        aud="monitor",
        exp=now + 300,
        nbf=now,
        iat=now,
        jti=str(uuid4()),
        sid=str(uuid4()),
        sub="u",
        roles=["MONITOR_ADMIN"],
        authVersion=2,
    )

    def signed(**changes):
        return jwt.encode(body | changes, private, algorithm="RS256", headers={"kid": "local"})

    assert authenticate(signed()).media["video"].camera_id == "CAM-01"
    for change in ({"exp": now - 1}, {"aud": "wrong"}, {"authVersion": 1}, {"iss": "wrong"}):
        with pytest.raises(Fault, match="40101"):
            authenticate(signed(**change))
    for change in ({"sub": "another"}, {"roles": ["STUDENT"]}, {"tokenType": "SERVICE"}):
        with pytest.raises(Fault, match="40301"):
            authenticate(signed(**change))
    catalog["users"]["u"]["mediaRefs"] = []
    path.write_text(json.dumps(catalog), encoding="utf-8")
    assert authenticate(signed()).media == {}
