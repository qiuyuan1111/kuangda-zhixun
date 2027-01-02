"""Suggested text models for the local assistant. Only the launch probe tests compatibility."""

import re
from datetime import UTC, datetime

import httpx

# Presets support Responses and function calling. They do not imply billing eligibility.
OPENAI_MODEL = "gpt-5.4-mini"
DEEPSEEK_MODEL = "deepseek-flash"
BASE_URLS = {"openai": "https://api.openai.com/v1", "deepseek": "https://api.deepseek.com"}
DEFAULTS = {"deepseek": DEEPSEEK_MODEL, "openai": OPENAI_MODEL}
PRESETS = {
    OPENAI_MODEL: "推荐 · 日常巡检",
    "gpt-5.4-mini-2026-03-17": "固定版本",
    "gpt-6-luna": "轻量分析",
}
# https://developers.openai.com/api/docs/deprecations
SHUTDOWN = {
    "gpt-4.1-nano": "2026-10-23",
    "gpt-4.1-nano-2025-04-14": "2026-10-23",
    "gpt-4o-2024-05-13": "2026-10-23",
    "gpt-5": "2026-12-11",
    "gpt-5-2025-08-07": "2026-12-11",
    "gpt-5-mini": "2026-12-11",
    "gpt-5-mini-2025-08-07": "2026-12-11",
    "gpt-5-nano": "2026-12-11",
    "gpt-5-nano-2025-08-07": "2026-12-11",
    "gpt-5-pro": "2026-12-11",
    "gpt-5-pro-2025-10-06": "2026-12-11",
    "gpt-4o": "2027-01-14",
    "gpt-4o-2024-08-06": "2027-01-14",
    "gpt-4o-2024-11-20": "2027-01-14",
    "gpt-4o-mini": "2027-01-14",
    "gpt-4o-mini-2024-07-18": "2027-01-14",
    "gpt-4.1": "2027-01-14",
    "gpt-4.1-2025-04-14": "2027-01-14",
    "gpt-4.1-mini": "2027-01-14",
    "gpt-4.1-mini-2025-04-14": "2027-01-14",
    "gpt-5.1": "2027-04-01",
    "gpt-5.1-2025-11-13": "2027-04-01",
    "gpt-5.4-nano": "2027-04-01",
    "gpt-5.4-nano-2026-03-17": "2027-04-01",
}


def retired(model):
    shutdown = SHUTDOWN.get(model)
    return bool(shutdown and shutdown <= datetime.now(UTC).date().isoformat())


def catalog(provider="openai"):
    if provider == "deepseek":
        return {
            "default": DEEPSEEK_MODEL,
            "presets": {DEEPSEEK_MODEL: "推荐 · 日常巡检", "deepseek-v4-pro": "复杂分析"},
            "shutdown": {},
            "retired": [],
        }
    return {
        "default": OPENAI_MODEL,
        "presets": PRESETS,
        "shutdown": SHUTDOWN,
        "retired": [name for name in SHUTDOWN if retired(name)],
    }


def list_text_models(key, transport=None, *, provider="openai"):
    pattern = (
        r"deepseek-[a-z0-9][a-z0-9.-]{0,110}"
        if provider == "deepseek"
        else r"gpt-(?:[4-9]|[1-9][0-9])[a-z0-9.-]{0,114}"
    )
    # No inference, project identifiers, model owners or provider error bodies in the reply.
    with httpx.Client(
        timeout=httpx.Timeout(10, connect=4),
        trust_env=False,
        follow_redirects=False,
        transport=transport,
    ) as client:
        result = (
            client.get(
                BASE_URLS[provider] + "/models",
                headers={"Authorization": "Bearer " + key.get_secret_value()},
            )
            .raise_for_status()
            .json()
        )
    if not isinstance(result, dict) or not isinstance(result.get("data"), list):
        raise ValueError("Invalid model list")
    return sorted(
        {
            name
            for row in result["data"]
            if isinstance(row, dict)
            and isinstance(name := row.get("id"), str)
            and re.fullmatch(pattern, name)
            and not re.search(
                r"-(audio|realtime|transcribe|tts|image|search|codex|deep-research|sk-)", name
            )
            and not retired(name)
        }
    )
