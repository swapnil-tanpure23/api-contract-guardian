import asyncio
import json

import httpx2
import pytest
import uvicorn
from mcp import Client
from mcp.client.streamable_http import streamable_http_client

from contract_server.__main__ import build_app
from contract_server.config import Settings
from contract_server.gateway import Gateway, GatewayError

EXPECTED_TOOLS = {
    "get_analysis", "get_findings", "get_consumer_impact", "get_explanations", "get_explanation_context",
    "explain_rule", "validate_openapi", "search_documentation", "generate_test_plan", "get_pull_request",
    "get_check_status", "read_file_at_commit", "request_pr_comment_approval", "post_pr_comment",
}


class Backend:
    """Scripted gateway endpoint; records what the server sent."""

    def __init__(self, status: int = 200, body: object = None, error: Exception | None = None) -> None:
        self.status, self.body, self.error = status, body if body is not None else {"output": {"ok": True}}, error
        self.requests: list[httpx2.Request] = []

    def __call__(self, request: httpx2.Request) -> httpx2.Response:
        self.requests.append(request)
        if self.error:
            raise self.error
        return httpx2.Response(self.status, json=self.body)

    def gateway(self) -> Gateway:
        return Gateway("http://backend", "svc-token", 5, httpx2.AsyncClient(transport=httpx2.MockTransport(self)))


def over_http(backend: Backend, scenario, headers: dict[str, str] | None = None):
    """Runs the scenario against the real HTTP app: headers only exist on a real transport."""

    async def main():
        settings = Settings(backend_internal_token="svc-token", _env_file=None)  # noqa: S106
        config = uvicorn.Config(build_app(settings, backend.gateway()), host="127.0.0.1", port=0, log_level="error")
        server = uvicorn.Server(config)
        task = asyncio.create_task(server.serve())
        while not server.started:  # noqa: ASYNC110 - uvicorn exposes only a flag
            await asyncio.sleep(0.01)
        port = server.servers[0].sockets[0].getsockname()[1]
        try:
            # The allowlisted Host is fixed; the test port is random.
            async with httpx2.AsyncClient(headers={"Host": "localhost:8100", **(headers or {})}) as http:
                transport = streamable_http_client(f"http://127.0.0.1:{port}/mcp", http_client=http)
                async with Client(transport) as client:
                    return await scenario(client)
        finally:
            server.should_exit = True
            await task

    return asyncio.run(main())


CAPABILITY = {"X-Workflow-Capability": "wfc_test"}


def test_exposes_exactly_the_expected_tools():
    result = over_http(Backend(), lambda c: c.list_tools())
    tools = {t.name: t for t in result.tools}
    assert set(tools) == EXPECTED_TOOLS
    assert set(tools["post_pr_comment"].input_schema["properties"]) == {"approval_id"}, "no content argument"
    assert [n for n, t in tools.items() if t.annotations.open_world_hint] == ["post_pr_comment"]


def test_forwards_arguments_and_the_callers_capability_unchanged():
    backend = Backend(body={"output": {"total": 0, "items": []}})
    result = over_http(backend, lambda c: c.call_tool("get_findings", {"limit": 5}), CAPABILITY)
    assert not result.is_error
    assert result.structured_content == {"total": 0, "items": []}
    sent = backend.requests[0]
    assert str(sent.url) == "http://backend/internal/v1/tools/get_findings"
    assert json.loads(sent.content) == {"limit": 5, "offset": 0}
    assert sent.headers["x-workflow-capability"] == "wfc_test"
    assert sent.headers["x-internal-token"] == "svc-token"
    assert sent.headers["x-tool-server"] == "contract-server"


def test_a_call_without_a_capability_never_reaches_the_backend():
    backend = Backend()
    result = over_http(backend, lambda c: c.call_tool("get_analysis", {}))
    assert result.is_error
    assert "CAPABILITY_INVALID" in result.content[0].text
    assert backend.requests == []


def test_gateway_refusals_keep_their_code():
    backend = Backend(409, {"error": {"code": "APPROVAL_PENDING", "message": "Waiting"}})
    args = {"approval_id": "0" * 8 + "-0000-0000-0000-" + "0" * 12}
    result = over_http(backend, lambda c: c.call_tool("post_pr_comment", args), CAPABILITY)
    assert result.is_error
    assert "APPROVAL_PENDING: Waiting" in result.content[0].text


def test_invalid_arguments_are_refused_locally():
    backend = Backend()
    result = over_http(backend, lambda c: c.call_tool("get_findings", {"limit": 100000}), CAPABILITY)
    assert result.is_error
    assert backend.requests == []


@pytest.mark.parametrize(("backend", "code"), [
    (Backend(error=httpx2.ReadTimeout("slow")), "GATEWAY_TIMEOUT"),
    (Backend(error=httpx2.ConnectError("down")), "GATEWAY_UNREACHABLE"),
    (Backend(500, {"unexpected": True}), "GATEWAY_ERROR"),
    (Backend(200, {"output": "x"}), "GATEWAY_ERROR"),
    (Backend(200, {"output": {"x": "y" * 2_000_001}}), "OUTPUT_TOO_LARGE"),
])
def test_gateway_failures_are_reported_and_not_retried(backend, code):
    with pytest.raises(GatewayError) as error:
        asyncio.run(backend.gateway().call("get_analysis", {}, "wfc_test"))
    assert error.value.code == code
    assert "svc-token" not in str(error.value)
    assert len(backend.requests) == 1
