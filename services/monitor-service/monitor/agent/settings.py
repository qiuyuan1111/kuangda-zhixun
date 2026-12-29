"""In-memory settings for one browser on the optional B replay host."""

import re
from dataclasses import dataclass
from typing import Literal

import httpx
from pydantic import BaseModel, ConfigDict, Field, SecretStr

from .models import DEEPSEEK_MODEL, list_text_models, retired
from .planner import Planner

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
    provider: Literal["openai", "deepseek"]
    model: str = Field(max_length=120)
    apiKey: SecretStr | None = None
    features: Switches


class ListModels(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, hide_input_in_errors=True)
    action: Literal["models"]
    provider: Literal["openai", "deepseek"] = "openai"
    apiKey: SecretStr | None = None


class Stop(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    action: Literal["stop"]


class SetupError(Exception):
    """Only messages written here may reach the management page."""


def service_error(response, *, listing=False):
    status = response.status_code
    if status == 401:
        return SetupError("认证失败，请检查 API Key 是否正确或已撤销。")
    if status == 402:
        return SetupError("API 余额不足，请检查所选服务的账户余额。")
    if status == 403:
        if listing:
            return SetupError("当前 Key 无权读取模型列表。可直接选预设或手动填写模型 ID。")
        return SetupError("当前项目无权调用此模型，请检查模型和 Responses 权限。")
    if status == 429:
        try:
            code = response.json()["error"]["code"]
        except (ValueError, TypeError, KeyError):
            code = None
        if code in ("insufficient_quota", "credit_balance_exhausted"):
            return SetupError("API 额度不足，请检查赠额有效期、账户余额和项目预算。")
        return SetupError("请求过于频繁，请稍后重试。")
    if status == 404 and not listing:
        return SetupError("模型不存在、已停用或项目无权访问。请重新读取可用模型。")
    if status == 400 and not listing:
        return SetupError("请检查模型 ID，选择支持 Responses 和函数调用的模型。")
    if listing:
        return SetupError("暂时无法读取模型列表，可稍后重试或直接选择预设。")
    return SetupError("模型服务暂时无法验证模型，请稍后重试。")


@dataclass(frozen=True)
class Active:
    features: Switches
    planner: Planner


class Control:
    """A failed connection check never replaces working settings."""

    def __init__(self):
        self.active = None

    def status(self, paid_calls, limit=LIMIT):
        active = self.active
        return {
            "running": active is not None,
            "provider": active.planner.provider if active else "deepseek",
            "model": active.planner.model if active else DEEPSEEK_MODEL,
            "features": active.features.model_dump() if active else dict.fromkeys(ACTIONS, False),
            "hasKey": bool(active and active.planner._key),
            "remaining": max(0, limit - paid_calls),
        }

    def select(self, action):
        if self.active and action in ACTIONS and getattr(self.active.features, action):
            return self.active.planner
        return Planner("rules")

    def _api_key(self, key, provider):
        if key is None and self.active and self.active.planner.provider == provider:
            key = self.active.planner._key
        if not key or not re.fullmatch(r"sk-[A-Za-z0-9_-]{8,2045}", key.get_secret_value()):
            raise SetupError("请填写以 sk- 开头的 API Key。")
        return key

    def list_models(self, request, *, transport=None):
        key = self._api_key(request.apiKey, request.provider)
        try:
            return list_text_models(key, transport, provider=request.provider)
        except httpx.HTTPStatusError as exc:
            raise service_error(exc.response, listing=True) from None
        except httpx.HTTPError:
            raise SetupError("未能连接模型服务，请检查网络或直接选择预设。") from None
        except ValueError:
            raise SetupError("模型列表格式异常，可直接选择预设或手动输入。") from None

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
        if retired(request.model):
            raise SetupError("此模型已停用，请选择其他模型。")
        key = self._api_key(request.apiKey, request.provider)
        previous = self.active.planner if self.active else None
        if (
            request.apiKey is None
            and previous
            and previous.provider == request.provider
            and previous.model == request.model
        ):
            self.active = Active(request.features, previous)
            return
        planner = Planner(request.provider, request.model, transport, key=key)
        if not reserve():
            raise SetupError("本次服务的 API 调用已达上限，请关闭三项 AI 开关使用本机规则。")
        try:
            # The probe contains no classroom or seat information.
            planner.choose({"缺帧": 0}, ["timing"])
        except httpx.HTTPStatusError as exc:
            raise service_error(exc.response) from None
        except httpx.HTTPError:
            raise SetupError("无法连接模型服务，请检查网络。") from None
        except (ValueError, TypeError, LookupError, StopIteration, UnicodeError):
            raise SetupError("模型没有返回可用的检查项，请更换模型。") from None
        self.active = Active(request.features, planner)
