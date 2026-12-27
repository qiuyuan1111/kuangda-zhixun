"""模型适配器与降级测试。"""

from __future__ import annotations

from gap_agent.model_adapter import (
    ModelUnavailableError,
    RuleFallbackModel,
    SafeModelAdapter,
    build_adapter_from_env,
)


class _FailingClient:
    """始终抛错的模型客户端替身。"""

    def __init__(self) -> None:
        self.calls = 0

    def generate(self, prompt: str, timeout_seconds: float) -> str:
        """模拟模型超时/异常。"""
        del prompt, timeout_seconds
        self.calls += 1
        raise ModelUnavailableError("timeout")


class _SuccessClient:
    """始终成功的模型客户端替身。"""

    def generate(self, prompt: str, timeout_seconds: float) -> str:
        """返回固定文本。"""
        del prompt, timeout_seconds
        return "LLM 结果"


def test_no_primary_uses_fallback() -> None:
    adapter = SafeModelAdapter(primary=None)
    response = adapter.generate("生成草稿")
    assert response.degraded
    assert response.source == "fallback"
    assert "TODO_HUMAN" in response.text


def test_success_primary_returns_llm() -> None:
    adapter = SafeModelAdapter(primary=_SuccessClient())
    response = adapter.generate("生成草稿")
    assert not response.degraded
    assert response.source == "llm"
    assert response.text == "LLM 结果"
    assert response.attempts == 1


def test_failure_retries_then_degrades_and_opens_circuit() -> None:
    failing = _FailingClient()
    adapter = SafeModelAdapter(primary=failing, max_retries=1, circuit_seconds=60.0)
    first = adapter.generate("生成草稿")
    assert first.degraded
    assert first.attempts == 2
    assert "TODO_HUMAN" in first.text
    assert failing.calls == 2
    second = adapter.generate("再次调用")
    assert second.degraded
    assert second.attempts == 0
    assert failing.calls == 2


def test_rule_fallback_model_output() -> None:
    text = RuleFallbackModel().generate("主题行\n更多内容", 5.0)
    assert "TODO_HUMAN" in text
    assert "主题行" in text


def test_build_adapter_from_env_switches_primary() -> None:
    assert not build_adapter_from_env({}).has_primary
    adapter = build_adapter_from_env(
        {
            "GAP_AGENT_LLM_BASE_URL": "https://llm.example.com/v1",
            "GAP_AGENT_LLM_API_KEY": "test-key",
            "GAP_AGENT_LLM_MODEL": "demo",
            "GAP_AGENT_LLM_TIMEOUT": "invalid",
        }
    )
    assert adapter.has_primary
