"""In-memory settings for one browser on the optional B replay host."""

import re
from dataclasses import dataclass
from typing import Literal

import httpx
from pydantic import BaseModel, ConfigDict, Field, SecretStr

from .planner import OPENAI_MODEL, Planner

ACTIONS = ("patrol", "diagnose", "review")
LIMIT = 30


class Switches(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)
    patrol: bool
    diagnose: bool
    review: bool

    def any_enabled(self):
        return any(self.model_dump().values())


class Start(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, hide_input_in_errors=True)
    action: Literal["start"]
    provider: Literal["openai", "ollama"]
    model: str = Field(max_length=120)
    apiKey: SecretStr | None = None
    features: Switches


class Stop(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    action: Literal["stop"]


class SetupError(Exception):
    """Only messages written here may reach the management page."""


@dataclass(frozen=True)
class Active:
    features: Switches
    planner: Planner


class Control:
    """A failed connection check never replaces working settings."""

    def __init__(self):
        self.active = None

    def status(self, paid_calls):
        active = self.active
        return {
            "running": active is not None,
            "provider": active.planner.provider if active else "openai",
            "model": active.planner.model if active else OPENAI_MODEL,
            "features": active.features.model_dump() if active else dict.fromkeys(ACTIONS, False),
            "hasKey": bool(active and active.planner._key),
            "remaining": max(0, LIMIT - paid_calls),
        }

    def select(self, action):
        if self.active and action in ACTIONS and getattr(self.active.features, action):
            return self.active.planner
        return Planner("rules")

    def start(self, request, reserve, *, transport=None):
        enabled = request.features.any_enabled()
        if not enabled:
            if request.apiKey is not None:
                raise SetupError("规则模式无需 API Key。")
            self.active = Active(request.features, Planner("rules"))
            return
        if request.model.lower().startswith("sk-") or not re.fullmatch(
            r"[a-zA-Z0-9][a-zA-Z0-9._:/-]{0,119}", request.model
        ):
            raise SetupError("请填写有效的模型名称。")
        previous = self.active.planner if self.active else None
        same_service = previous and previous.provider == request.provider
        key = request.apiKey
        if request.provider == "openai":
            if key is None and same_service:
                key = previous._key
            if not key or not re.fullmatch(r"sk-[A-Za-z0-9_-]{8,2045}", key.get_secret_value()):
                raise SetupError("请填写以 sk- 开头的 OpenAI API Key。")
        elif key is not None:
            raise SetupError("本机 Ollama 无需 API Key。")
        if same_service and previous.model == request.model and request.apiKey is None:
            self.active = Active(request.features, previous)
            return
        planner = Planner(request.provider, request.model, transport, key=key)
        if request.provider == "openai" and not reserve():
            raise SetupError("本次服务的 API 调用已达上限，可切换为本机规则或 Ollama。")
        try:
            # The probe contains no classroom or seat information.
            planner.choose({"缺帧": 0}, ["timing"])
        except httpx.HTTPStatusError as exc:
            if exc.response.status_code in (401, 403):
                raise SetupError("认证失败，请检查 API Key 和模型权限。") from None
            if exc.response.status_code == 429:
                raise SetupError("模型服务限流或额度不足，请稍后重试。") from None
            raise SetupError("服务拒绝请求，请核对模型名称和接口配置。") from None
        except httpx.HTTPError:
            raise SetupError("无法连接模型服务，请检查网络或本机服务。") from None
        except (ValueError, TypeError, LookupError, StopIteration, UnicodeError):
            raise SetupError("模型没有返回可用的检查项，请更换模型。") from None
        self.active = Active(request.features, planner)
