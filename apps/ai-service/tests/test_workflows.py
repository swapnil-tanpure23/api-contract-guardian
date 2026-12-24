import asyncio
import json

import httpx
import pytest
from fastapi.testclient import TestClient
from mcp import Client
from mcp.server.mcpserver import MCPServer
from mcp.server.mcpserver.exceptions import ToolError
from pydantic import SecretStr

from app import main
from app.config import Settings, get_settings
from app.providers import DisabledProvider
from app.workflows.checkpoints import BackendCheckpointStore, CheckpointError
from app.workflows.comment import compose, plain
from app.workflows.runner import RunStatus, WorkflowRunRequest, WorkflowUnavailable, execute, run_workflow
from app.workflows.tools import McpTools, ToolCallError

FP = "0123456789abcdef0123456789abcdef"
RUN = "11111111-1111-1111-1111-111111111111"
APPROVAL = "22222222-2222-2222-2222-222222222222"
CAPABILITY = "wfc_super-secret-capability"
FINDING = {
    "fingerprint": FP, "ruleId": "CG-REQ-013", "compatibility": "BREAKING", "severity": "HIGH",
    "title": "Request property became required", "operation": "POST /payments", "location": "reference",
    "rootCauseKey": "r1",
}
SCENARIO = {"id": "S1", "title": "Old requests still work", "operation": "POST /payments", "kind": "REGRESSION",
            "priority": "HIGH", "findings": [FP], "steps": ["Send it"], "expected": "Accepted", "status": "PLANNED",
            "source": "BASELINE"}


class Backend:
    """The gateway's observable behaviour, including its approval rules."""

    def __init__(self, pull_request: bool = True) -> None:
        self.approval: dict | None = None
        self.posted: list[str] = []
        self.calls: list[str] = []
        self.fail: dict[str, list[str]] = {}
        self.pull_request = {"repository": "acme/pay", "number": 42} if pull_request else {}

    async def call(self, tool: str, **args) -> dict:
        self.calls.append(tool)
        if self.fail.get(tool):
            raise ToolCallError(tool, self.fail[tool].pop(0))
        return getattr(self, "_" + tool)(**args)

    def _get_analysis(self):
        return {"specPath": "openapi.yaml", "summary": {"breaking": 1, "potentiallyBreaking": 0}}

    def _get_findings(self, compatibility, limit, offset):
        return {"total": 1, "items": [FINDING][offset:]}

    def _get_consumer_impact(self):
        return {"consumers": [{"name": "checkout-web"}]}

    def _get_pull_request(self):
        return {"pullRequest": self.pull_request}

    def _get_explanations(self):
        return {"aiStatus": "NOT_REQUESTED", "explanations": []}

    def _get_explanation_context(self, max_root_causes):
        evidence = {k: v for k, v in FINDING.items() if k != "rootCauseKey"}
        return {"analysisId": "a-1", "findings": [{**evidence, "description": "d", "contextIds": []}], "context": []}

    def _generate_test_plan(self):
        return {"analysisId": "a-1", "generator": "baseline-v1", "scenarios": [SCENARIO]}

    def _request_pr_comment_approval(self, body):
        if self.approval is None:
            self.approval = {"approvalId": APPROVAL, "status": "PENDING", "payloadSha256": "0" * 64, "body": body}
        return {k: v for k, v in self.approval.items() if k != "body"}

    def _post_pr_comment(self, approval_id):
        if self.approval["status"] == "PENDING":
            raise ToolCallError("post_pr_comment", "APPROVAL_PENDING")
        self.posted.append(self.approval["body"])
        self.approval["status"] = "EXECUTED"
        return {"status": "EXECUTED", "result": {"commentId": 7}}


class Store:
    def __init__(self) -> None:
        self.version, self.data = 0, None

    async def load(self):
        return self.version, self.data

    async def save(self, expected_version, data):
        if expected_version != self.version:
            raise CheckpointError("CHECKPOINT_CONFLICT", False)
        self.version, self.data = self.version + 1, data
        return self.version


class Model:
    name, model = "fake", "fake-model"

    def __init__(self, scenarios: list[dict]) -> None:
        self.scenarios = scenarios

    async def complete_json(self, message, task=None):
        if task is None:
            return {"explanations": []}
        return {"scenarios": self.scenarios}


def attempt(backend, store, publish=True, provider=None):
    """One attempt in a fresh saver and graph, as after a process restart."""
    request = WorkflowRunRequest(runId=RUN, workflowType="CONTRACT_REVIEW", analysisId=RUN,
                                 capability=CAPABILITY, publishComment=publish)
    return asyncio.run(execute(request, backend, store, provider or DisabledProvider()))


# ---------------------------------------------------------------- the graph


def test_completes_without_publishing_when_not_asked():
    backend = Backend()
    result = attempt(backend, Store(), publish=False)
    assert result.status == RunStatus.COMPLETED
    assert result.result["testPlan"]["scenarios"] == [SCENARIO]
    assert result.result["explanationsUsed"] == 1
    assert "1 breaking" in result.result["summary"]
    assert not {"request_pr_comment_approval", "post_pr_comment", "get_pull_request"} & set(backend.calls)


def test_publishing_needs_a_pull_request():
    backend = Backend(pull_request=False)
    assert attempt(backend, Store()).status == RunStatus.COMPLETED
    assert "request_pr_comment_approval" not in backend.calls


def test_waits_for_approval_then_a_new_process_posts_once():
    backend, store = Backend(), Store()
    waiting = attempt(backend, store)
    assert waiting.status == RunStatus.AWAITING_APPROVAL
    assert waiting.result["comment"] == {"status": "PENDING", "approvalId": APPROVAL}
    assert "post_pr_comment" not in backend.calls

    # Woken without a decision: it asks again and keeps waiting.
    assert attempt(backend, store).status == RunStatus.AWAITING_APPROVAL
    assert backend.posted == []

    backend.approval["status"] = "APPROVED"
    done = attempt(backend, store)
    assert done.status == RunStatus.COMPLETED
    assert done.result["comment"]["status"] == "POSTED"
    assert done.result["comment"]["commentId"] == 7
    assert len(backend.posted) == 1
    assert backend.calls.count("get_findings") == 1, "finished steps are not repeated"

    again = attempt(backend, store)
    assert again.result == done.result
    assert len(backend.posted) == 1


def test_a_rejection_finishes_without_posting():
    backend, store = Backend(), Store()
    attempt(backend, store)
    backend.approval["status"] = "REJECTED"
    done = attempt(backend, store)
    assert done.status == RunStatus.COMPLETED
    assert done.result["comment"]["status"] == "REJECTED"
    assert "post_pr_comment" not in backend.calls


@pytest.mark.parametrize(("code", "status"), [
    ("EXECUTION_IN_DOUBT", "IN_DOUBT"), ("GATEWAY_TIMEOUT", "IN_DOUBT"), ("GITHUB_REJECTED", "FAILED")])
def test_a_failed_post_is_reported_and_not_repeated(code, status):
    backend, store = Backend(), Store()
    attempt(backend, store)
    backend.approval["status"] = "APPROVED"
    backend.fail["post_pr_comment"] = [code]
    assert attempt(backend, store).result["comment"]["status"] == status
    assert backend.calls.count("post_pr_comment") == 1


def test_an_interrupted_run_resumes_after_the_last_finished_step():
    backend, store = Backend(), Store()
    backend.fail["generate_test_plan"] = ["GATEWAY_UNREACHABLE"]
    with pytest.raises(WorkflowUnavailable):
        attempt(backend, store, publish=False)
    assert attempt(backend, store, publish=False).status == RunStatus.COMPLETED
    assert backend.calls.count("get_analysis") == 1
    assert backend.calls.count("get_explanations") == 1
    assert backend.calls.count("generate_test_plan") == 2


def test_permanent_errors_and_conflicts_fail_the_attempt():
    backend = Backend()
    backend.fail["get_analysis"] = ["CAPABILITY_INVALID"]
    failed = attempt(backend, Store())
    assert (failed.status, failed.error_code) == (RunStatus.FAILED, "CAPABILITY_INVALID")

    class Overtaken(Store):
        async def save(self, expected_version, data):
            raise CheckpointError("CHECKPOINT_CONFLICT", False)

    assert attempt(Backend(), Overtaken()).error_code == "CHECKPOINT_CONFLICT"


def test_checkpoints_are_json_without_the_capability_and_stay_compact():
    backend, store = Backend(), Store()
    attempt(backend, store)
    data = json.loads(store.data)
    assert len(data["checkpoints"]) == 1, "only the latest checkpoint is kept"
    import base64
    decoded = b"".join(base64.b64decode(b["value"][1]) for b in data["blobs"] + data["writes"])
    assert b"Request property became required" in decoded
    assert b"capability" not in decoded and CAPABILITY.encode() not in decoded
    assert {b["value"][0] for b in data["blobs"]} <= {"msgpack", "null", "empty"}, "never pickle"


def test_an_unreadable_checkpoint_fails_instead_of_starting_over():
    store = Store()
    store.data = '{"format": 99}'
    assert attempt(Backend(), store).error_code == "CHECKPOINT_UNREADABLE"


def test_model_scenarios_are_added_only_with_real_findings():
    good = {"title": "Empty reference", "operation": "POST /payments", "kind": "NEGATIVE", "priority": "LOW",
            "findings": [FP], "steps": ["Send an empty reference"], "expected": "Rejected"}
    result = attempt(Backend(), Store(), publish=False, provider=Model([good, {**good, "findings": ["f" * 32]}]))
    scenarios = result.result["testPlan"]["scenarios"]
    assert [s["source"] for s in scenarios] == ["BASELINE", "AGENT"]
    assert scenarios[1]["status"] == "PLANNED"

    claims = attempt(Backend(), Store(), publish=False, provider=Model([{**good, "status": "PASSED"}]))
    assert claims.result["testPlan"]["scenarios"] == [SCENARIO], "invalid output falls back to the baseline"


# ---------------------------------------------------------------- the comment


def test_comment_text_is_inert():
    text = plain("[x](https://evil.example) @team #12 <img src=x>\n# H `code` www.evil.example")
    assert "https://" not in text and "@team" not in text and "#12" not in text and "www.evil" not in text
    assert "\n" not in text and "\\<img" in text and "\\[x\\]" in text


def test_comment_lists_root_causes_once_and_says_tests_were_not_run():
    body = compose({"analysis": {"specPath": "a`b.yaml", "summary": {"breaking": 2}},
                    "findings": [FINDING, {**FINDING, "fingerprint": "f" * 32}],
                    "impact": {"consumers": [{"name": "checkout-web"}]}, "test_plan": {"scenarios": [SCENARIO]}})
    assert body.count("Request property became required") == 1
    assert "`ab.yaml`" in body and "checkout-web" in body and "not run" in body


# ---------------------------------------------------------------- MCP client


def mcp_server(errors: list[str], calls: list[str]) -> MCPServer:
    server = MCPServer(name="t")

    def respond(name: str) -> dict:
        calls.append(name)
        if errors:
            raise ToolError(errors.pop(0))
        return {"ok": True}

    @server.tool()
    async def get_analysis() -> dict[str, bool]:
        return respond("get_analysis")

    @server.tool()
    async def post_pr_comment(approval_id: str) -> dict[str, bool]:
        return respond("post_pr_comment")

    return server


def call_tool(tool: str, errors: list[str], **args):
    calls: list[str] = []

    async def go():
        async with Client(mcp_server(errors, calls)) as client:
            try:
                return await McpTools(client, 5, backoff_seconds=0).call(tool, **args)
            except ToolCallError as exc:
                return exc.code

    return asyncio.run(go()), calls


def test_reads_are_retried_on_transient_errors_only():
    assert call_tool("get_analysis", ["GATEWAY_TIMEOUT: slow"]) == ({"ok": True}, ["get_analysis"] * 2)
    assert call_tool("get_analysis", ["GATEWAY_TIMEOUT: slow"] * 9) == ("GATEWAY_TIMEOUT", ["get_analysis"] * 3)
    assert call_tool("get_analysis", ["NOT_FOUND: gone"]) == ("NOT_FOUND", ["get_analysis"])


def test_the_write_tool_is_never_retried():
    assert call_tool("post_pr_comment", ["GATEWAY_TIMEOUT: slow"], approval_id="a") == (
        "GATEWAY_TIMEOUT", ["post_pr_comment"])


def test_tools_off_the_allowlist_are_not_sent():
    assert call_tool("run_shell", []) == ("TOOL_NOT_ALLOWED", [])


# ---------------------------------------------------------------- checkpoint HTTP client


def test_checkpoint_store_sends_credentials_and_never_repeats_a_save():
    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.method == "GET":
            return httpx.Response(503) if len(seen) == 1 else httpx.Response(200, json={"version": 3, "data": "x"})
        return httpx.Response(409, json={"error": {"code": "CHECKPOINT_CONFLICT"}})

    async def go():
        async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
            store = BackendCheckpointStore(client, "http://backend/", RUN, "svc", CAPABILITY, backoff_seconds=0)
            assert await store.load() == (3, "x")
            with pytest.raises(CheckpointError) as error:
                await store.save(3, "y")
            return error.value

    error = asyncio.run(go())
    assert (error.code, error.transient) == ("CHECKPOINT_CONFLICT", False)
    assert [r.method for r in seen] == ["GET", "GET", "PUT"]
    assert seen[0].headers["X-Workflow-Capability"] == CAPABILITY
    assert str(seen[0].url) == f"http://backend/internal/v1/workflows/{RUN}/checkpoint"


# ---------------------------------------------------------------- endpoint

BODY = {"runId": RUN, "workflowType": "CONTRACT_REVIEW", "analysisId": RUN, "capability": CAPABILITY,
        "publishComment": False}


def test_endpoint_reports_missing_configuration_without_leaking_the_capability():
    main.app.dependency_overrides[get_settings] = lambda: Settings(_env_file=None, backend_internal_token=None)
    try:
        with TestClient(main.app) as client:
            response = client.post("/v1/workflows/runs", json=BODY)
            assert response.status_code == 200
            assert response.json()["errorCode"] == "WORKFLOWS_NOT_CONFIGURED"
            assert CAPABILITY not in response.text
            assert client.post("/v1/workflows/runs", json={**BODY, "workflowType": "OTHER"}).status_code == 422
    finally:
        main.app.dependency_overrides.clear()


def test_an_unreachable_mcp_server_is_retryable():
    settings = Settings(_env_file=None, backend_internal_token=SecretStr("t"), contract_mcp_url="http://127.0.0.1:9/mcp")
    with pytest.raises(WorkflowUnavailable):
        asyncio.run(run_workflow(WorkflowRunRequest(**BODY), settings, DisabledProvider()))
