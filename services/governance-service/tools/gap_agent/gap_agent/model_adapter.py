"""EGCA 模型适配器：可选 LLM 客户端与确定性模板降级。

``SafeModelAdapter`` 对外提供统一的 ``generate`` 接口：主模型失败、超时或
返回非法内容时重试 1 次，仍失败则熔断并降级到 ``RuleFallbackModel``，
降级结果带 ``TODO_HUMAN`` 标记，不阻塞扫描与台账流程。
"""

from __future__ import annotations

import json
import logging
import os
import socket
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from typing import Mapping, Protocol

LOGGER = logging.getLogger(__name__)


class ModelUnavailableError(RuntimeError):
    """模型调用失败或返回非法内容时抛出的异常。"""


@dataclass(frozen=True)
class ModelResponse:
    """模型生成结果。

    Attributes:
        text: 生成文本。
        source: 来源标识（``llm`` 或 ``fallback``）。
        degraded: 是否发生降级。
        attempts: 实际尝试次数。
    """

    text: str
    source: str
    degraded: bool
    attempts: int = 1


class ModelClient(Protocol):
    """模型客户端协议。"""

    def generate(self, prompt: str, timeout_seconds: float) -> str:
        """根据提示词生成文本。

        Args:
            prompt: 提示词。
            timeout_seconds: 超时时间（秒）。

        Returns:
            模型返回文本。

        Raises:
            ModelUnavailableError: 调用失败或返回非法内容时抛出。
        """
        ...


class RuleFallbackModel:
    """确定性模板降级模型。"""

    def generate(self, prompt: str, timeout_seconds: float) -> str:
        """返回带人工待办标记的结构化骨架。

        Args:
            prompt: 提示词。

        Returns:
            带 ``TODO_HUMAN`` 标记的文本。
        """
        del timeout_seconds
        headline = prompt.strip().splitlines()[0] if prompt.strip() else "EGCA 草稿"
        return (
            f"TODO_HUMAN: 模型不可用，已降级为模板骨架。\n"
            f"- 主题: {headline[:80]}\n"
            f"- 待人工补充事实与证据引用\n"
        )


class HttpChatClient:
    """OpenAI 兼容的 HTTP 聊天客户端（仅标准库实现）。

    Args:
        base_url: 服务基地址，例如 ``https://api.example.com/v1``。
        api_key: 访问密钥，仅从环境变量读取，不写入日志。
        model: 模型名称。
    """

    def __init__(self, base_url: str, api_key: str, model: str) -> None:
        self._endpoint = base_url.rstrip("/") + "/chat/completions"
        self._api_key = api_key
        self._model = model

    def generate(self, prompt: str, timeout_seconds: float) -> str:
        """调用聊天补全接口并返回文本。

        Args:
            prompt: 提示词。
            timeout_seconds: 超时时间（秒）。

        Returns:
            模型输出文本。

        Raises:
            ModelUnavailableError: 网络异常、超时或响应格式非法时抛出。
        """
        payload = {
            "model": self._model,
            "messages": [{"role": "user", "content": prompt}],
            "temperature": 0,
        }
        request = urllib.request.Request(
            self._endpoint,
            data=json.dumps(payload).encode("utf-8"),
            method="POST",
            headers={
                "Authorization": f"Bearer {self._api_key}",
                "Content-Type": "application/json",
            },
        )
        try:
            with urllib.request.urlopen(request, timeout=timeout_seconds) as response:
                raw = response.read().decode("utf-8")
            body = json.loads(raw)
            content = body["choices"][0]["message"]["content"]
        except (
            urllib.error.URLError,
            socket.timeout,
            TimeoutError,
            json.JSONDecodeError,
            KeyError,
            IndexError,
            TypeError,
            OSError,
        ) as exc:
            LOGGER.warning("LLM 调用失败: %s", type(exc).__name__)
            raise ModelUnavailableError(type(exc).__name__) from exc
        if not isinstance(content, str) or not content.strip():
            raise ModelUnavailableError("模型返回空内容")
        return content


class SafeModelAdapter:
    """带重试、熔断与模板降级的模型适配器。

    Args:
        primary: 主模型客户端；为空时直接使用降级模型。
        fallback: 降级模型。
        timeout_seconds: 单次调用超时。
        max_retries: 失败后的重试次数（不含首次）。
        circuit_seconds: 熔断持续时间（秒）。
    """

    def __init__(
        self,
        primary: ModelClient | None,
        fallback: ModelClient | None = None,
        timeout_seconds: float = 30.0,
        max_retries: int = 1,
        circuit_seconds: float = 60.0,
    ) -> None:
        self._primary = primary
        self._fallback = fallback or RuleFallbackModel()
        self._timeout_seconds = timeout_seconds
        self._max_retries = max_retries
        self._circuit_seconds = circuit_seconds
        self._circuit_open_until = 0.0

    @property
    def has_primary(self) -> bool:
        """是否配置了主模型客户端。"""
        return self._primary is not None

    def generate(self, prompt: str) -> ModelResponse:
        """生成文本，失败时降级。

        Args:
            prompt: 提示词。

        Returns:
            :class:`ModelResponse`。
        """
        if self._primary is None:
            return self._fallback_response(prompt, attempts=0)
        if time.monotonic() < self._circuit_open_until:
            LOGGER.info("模型熔断中，直接使用模板降级")
            return self._fallback_response(prompt, attempts=0)
        attempts = 0
        for _ in range(self._max_retries + 1):
            attempts += 1
            try:
                text = self._primary.generate(prompt, self._timeout_seconds)
                return ModelResponse(text=text, source="llm", degraded=False, attempts=attempts)
            except ModelUnavailableError as exc:
                LOGGER.warning("模型调用失败 attempt=%d error=%s", attempts, exc)
        self._circuit_open_until = time.monotonic() + self._circuit_seconds
        return self._fallback_response(prompt, attempts=attempts)

    def _fallback_response(self, prompt: str, attempts: int) -> ModelResponse:
        """构造降级响应。"""
        try:
            text = self._fallback.generate(prompt, self._timeout_seconds)
        except ModelUnavailableError:
            text = "TODO_HUMAN: 降级模型不可用，请人工补充草稿。\n"
        return ModelResponse(text=text, source="fallback", degraded=True, attempts=attempts)


def build_adapter_from_env(env: Mapping[str, str] | None = None) -> SafeModelAdapter:
    """根据环境变量构造模型适配器。

    未配置 ``GAP_AGENT_LLM_BASE_URL`` 或 ``GAP_AGENT_LLM_API_KEY`` 时
    返回仅使用模板降级的适配器。

    Args:
        env: 环境变量映射，默认读取 ``os.environ``。

    Returns:
        :class:`SafeModelAdapter`。
    """
    values = env if env is not None else os.environ
    base_url = values.get("GAP_AGENT_LLM_BASE_URL", "").strip()
    api_key = values.get("GAP_AGENT_LLM_API_KEY", "").strip()
    model = values.get("GAP_AGENT_LLM_MODEL", "default").strip() or "default"
    try:
        timeout = float(values.get("GAP_AGENT_LLM_TIMEOUT", "30"))
    except ValueError:
        LOGGER.warning("GAP_AGENT_LLM_TIMEOUT 非法，使用默认值 30")
        timeout = 30.0
    primary: ModelClient | None = None
    if base_url and api_key:
        primary = HttpChatClient(base_url, api_key, model)
    return SafeModelAdapter(primary=primary, timeout_seconds=timeout)
