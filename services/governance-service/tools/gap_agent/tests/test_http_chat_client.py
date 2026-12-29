"""HttpChatClient 本地 HTTP 桩测试（不访问外部真实 LLM）。"""

from __future__ import annotations

import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

from gap_agent.model_adapter import (
    HttpChatClient,
    ModelUnavailableError,
    SafeModelAdapter,
)


class _StubHandler(BaseHTTPRequestHandler):
    """本地 OpenAI 兼容接口桩。"""

    response_body = b""
    status_code = 200

    def do_POST(self) -> None:  # noqa: N802 - http.server 约定
        """记录请求并返回预设响应。"""
        length = int(self.headers.get("Content-Length", "0"))
        self.rfile.read(length)
        self.send_response(self.status_code)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(self.response_body)

    def log_message(self, format: str, *args: object) -> None:  # noqa: A002
        """静默 HTTP 桩日志。"""
        del format, args


@pytest.fixture
def stub_server():
    """启动本地 HTTP 桩并返回 (url, handler 类)。"""
    server = ThreadingHTTPServer(("127.0.0.1", 0), _StubHandler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        host, port = server.server_address
        yield f"http://{host}:{port}/v1", _StubHandler
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)


def test_http_chat_client_parses_success_response(stub_server) -> None:
    url, handler = stub_server
    handler.status_code = 200
    handler.response_body = json.dumps(
        {"choices": [{"message": {"content": "LLM 桩响应"}}]}, ensure_ascii=False
    ).encode("utf-8")
    client = HttpChatClient(url, "test-key", "stub-model")
    assert client.generate("提示词", 5.0) == "LLM 桩响应"


def test_http_chat_client_rejects_malformed_and_empty_response(stub_server) -> None:
    url, handler = stub_server
    handler.status_code = 200
    handler.response_body = b"not-json"
    client = HttpChatClient(url, "test-key", "stub-model")
    with pytest.raises(ModelUnavailableError):
        client.generate("提示词", 5.0)
    handler.response_body = json.dumps(
        {"choices": [{"message": {"content": "   "}}]}
    ).encode("utf-8")
    with pytest.raises(ModelUnavailableError):
        client.generate("提示词", 5.0)


def test_http_chat_client_http_error_raises_model_unavailable(stub_server) -> None:
    url, handler = stub_server
    handler.status_code = 500
    handler.response_body = b"{}"
    client = HttpChatClient(url, "test-key", "stub-model")
    with pytest.raises(ModelUnavailableError):
        client.generate("提示词", 5.0)


def test_safe_adapter_with_http_stub_is_not_degraded(stub_server) -> None:
    url, handler = stub_server
    handler.status_code = 200
    handler.response_body = json.dumps(
        {"choices": [{"message": {"content": "非降级桩响应"}}]}, ensure_ascii=False
    ).encode("utf-8")
    adapter = SafeModelAdapter(primary=HttpChatClient(url, "test-key", "stub-model"))
    response = adapter.generate("提示词")
    assert not response.degraded
    assert response.source == "llm"
    assert response.text == "非降级桩响应"
