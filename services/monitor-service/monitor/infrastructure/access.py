"""校验 Auth 签发的管理员身份。授权清单中每条素材同时限定教室、机位和来源。"""

from pathlib import Path

import jwt
from pydantic import BaseModel, ConfigDict, ValidationError

from ..application import Asset, Principal
from ..domain import Fault


class Grant(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    authVersion: int
    mediaRefs: list[str]


class Catalog(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    users: dict[str, Grant]
    media: dict[str, Asset]

    @classmethod
    def read(cls, path: Path):
        try:
            return cls.model_validate_json(path.read_bytes())
        except (OSError, ValidationError) as exc:
            raise Fault(50301) from exc


def verify_token(keys, issuer, audience, token, required=()):
    try:
        header = jwt.get_unverified_header(token)
        if header.get("alg") != "RS256" or not header.get("kid"):
            raise Fault(40101)
        key = keys.get_signing_key(header["kid"]).key
        return jwt.decode(
            token,
            key,
            algorithms=["RS256"],
            issuer=issuer,
            audience=audience,
            options={
                "require": [
                    "iss",
                    "aud",
                    "exp",
                    "nbf",
                    "iat",
                    "jti",
                    "sub",
                    *required,
                ]
            },
        )
    except jwt.PyJWKClientConnectionError as exc:
        raise Fault(50301) from exc
    except (jwt.PyJWTError, ValueError, TypeError, OverflowError) as exc:
        raise Fault(40101) from exc


class AdminAccess:
    def __init__(self, keys: jwt.PyJWKClient, issuer: str, audience: str, catalog: Path):
        self.keys, self.issuer, self.audience = keys, issuer, audience
        self.catalog = catalog

    def __call__(self, token: str) -> Principal:
        claims = verify_token(
            self.keys, self.issuer, self.audience, token, ("sid", "roles", "authVersion")
        )
        subject = claims["sub"]
        if (
            not isinstance(subject, str)
            or not subject.strip()
            or len(subject) > 64
            or not claims["sid"]
            or not claims["jti"]
            or type(claims["authVersion"]) is not int
        ):
            raise Fault(40101)
        if (
            "clientId" in claims
            or str(claims.get("tokenType", "")).upper() == "SERVICE"
            or not isinstance(claims["roles"], list)
            or "MONITOR_ADMIN" not in claims["roles"]
        ):
            raise Fault(40301)
        catalog = Catalog.read(self.catalog)
        grant = catalog.users.get(subject)
        if not grant:
            raise Fault(40301)
        if grant.authVersion != claims["authVersion"]:
            raise Fault(40101)
        return Principal(
            subject, {ref: catalog.media[ref] for ref in grant.mediaRefs if ref in catalog.media}
        )
