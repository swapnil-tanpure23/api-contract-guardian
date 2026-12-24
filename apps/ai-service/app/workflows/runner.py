"""Runs one attempt of a workflow: restore the checkpoint, continue the graph, report where it stopped."""

import asyncio
import logging
import os
from enum import StrEnum
from typing import Any, Literal

import httpx
import httpx2
from langgraph.types import Command
from mcp import Client
from mcp.client.streamable_http import streamable_http_client
from pydantic import BaseModel, ConfigDict, Field, SecretStr

from app.config import Settings
from app.providers import LlmProvider
from app.workflows.checkpoints import BackendCheckpointStore, BackendSaver, CheckpointError, CheckpointStore
from app.workflows.contract_review import PROMPT_VERSIONS, ContractReview, ReviewState, summarize
from app.workflows.tools import McpTools, ToolCaller, ToolCallError

# Workflow state is customer contract data: never let an inherited variable export it to a tracing service.
os.environ["LANGSMITH_TRACING"] = "false"
os.environ["LANGCHAIN_TRACING_V2"] = "false"

log = logging.getLogger(__name__)


class WorkflowRunRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    run_id: str = Field(alias="runId", pattern=r"^[0-9a-f-]{36}$")
    workflow_type: Literal["CONTRACT_REVIEW"] = Field(alias="workflowType")
    analysis_id: str = Field(alias="analysisId", pattern=r"^[0-9a-f-]{36}$")
    capability: SecretStr
    publish_comment: bool = Field(default=False, alias="publishComment")


class RunStatus(StrEnum):
    COMPLETED = "COMPLETED"
    AWAITING_APPROVAL = "AWAITING_APPROVAL"
    FAILED = "FAILED"


class WorkflowRunResponse(BaseModel):
    run_id: str = Field(serialization_alias="runId")
    status: RunStatus
    provider: str
    model: str | None = None
    prompt_version: str = Field(default=PROMPT_VERSIONS, serialization_alias="promptVersion")
    result: dict[str, Any] | None = None
    error_code: str | None = Field(default=None, serialization_alias="errorCode")
    error_message: str | None = Field(default=None, serialization_alias="errorMessage")


class WorkflowUnavailable(Exception):
    """Stopped by something temporary. The backend retries and the run resumes from its checkpoint."""


async def run_workflow(request: WorkflowRunRequest, settings: Settings, provider: LlmProvider) -> WorkflowRunResponse:
    """Connects the run to the MCP server and the backend. The capability lives only in these headers."""
    token = settings.backend_internal_token
    if token is None:
        return _failed(request, provider, "WORKFLOWS_NOT_CONFIGURED", "BACKEND_INTERNAL_TOKEN is not set")
    capability = request.capability.get_secret_value()
    outcome: WorkflowRunResponse | WorkflowUnavailable | None = None
    try:
        async with (
            asyncio.timeout(settings.workflow_timeout_seconds),
            httpx.AsyncClient(timeout=30) as backend,
            httpx2.AsyncClient(headers={"X-Workflow-Capability": capability},
                               timeout=settings.tool_timeout_seconds) as http,
            Client(streamable_http_client(settings.contract_mcp_url, http_client=http)) as client,
        ):
            store = BackendCheckpointStore(backend, settings.backend_url, request.run_id, token.get_secret_value(),
                                           capability)
            try:
                outcome = await execute(request, McpTools(client, settings.tool_timeout_seconds), store, provider)
            except WorkflowUnavailable as exc:
                outcome = exc  # raised outside the MCP client's task group, which would wrap it
    except TimeoutError as exc:
        raise WorkflowUnavailable("WORKFLOW_TIMEOUT") from exc
    except Exception as exc:  # connecting or closing the MCP session
        if outcome is None:
            log.warning("workflow connection failed run=%s type=%s", request.run_id, type(exc).__name__)
            raise WorkflowUnavailable("MCP_UNAVAILABLE") from exc
    if isinstance(outcome, WorkflowUnavailable):
        raise outcome
    assert outcome is not None
    return outcome


async def execute(request: WorkflowRunRequest, tools: ToolCaller, store: CheckpointStore,
                  provider: LlmProvider) -> WorkflowRunResponse:
    saver = BackendSaver(store, request.run_id)
    config: Any = {"configurable": {"thread_id": request.run_id}, "recursion_limit": 20}
    graph = ContractReview(tools, provider).compile(saver)
    try:
        restored = await saver.load()
        snapshot = await graph.aget_state(config) if restored else None
        if snapshot is None:
            await graph.ainvoke(ReviewState(publish=request.publish_comment), config, durability="sync")
        elif snapshot.interrupts:
            # The value is not trusted or used: the step asks the backend for the actual decision.
            await graph.ainvoke(Command(resume="recheck"), config, durability="sync")
        elif snapshot.next:
            await graph.ainvoke(None, config, durability="sync")
        await saver.flush()
        snapshot = await graph.aget_state(config)
    except (ToolCallError, CheckpointError) as exc:
        if exc.transient:
            raise WorkflowUnavailable(exc.code) from exc
        log.warning("workflow failed run=%s code=%s", request.run_id, exc.code)
        return _failed(request, provider, exc.code, str(exc))
    waiting = bool(snapshot.interrupts)
    log.info("workflow stopped run=%s waiting=%s resumed=%s", request.run_id, waiting, restored)
    return WorkflowRunResponse(
        run_id=request.run_id,
        status=RunStatus.AWAITING_APPROVAL if waiting else RunStatus.COMPLETED,
        provider=provider.name,
        model=provider.model,
        result=_result(snapshot.values, snapshot.interrupts),
    )


def _result(state: ReviewState, interrupts: tuple) -> dict[str, Any]:
    result: dict[str, Any] = {
        "summary": state.get("summary") or summarize(state),
        "testPlan": state["test_plan"],
        "explanationsUsed": len(state.get("explanations", [])),
    }
    if interrupts:
        result["comment"] = {"status": "PENDING", **interrupts[0].value}
    elif state.get("comment"):
        result["comment"] = state["comment"]
    return result


def _failed(request: WorkflowRunRequest, provider: LlmProvider, code: str, message: str) -> WorkflowRunResponse:
    return WorkflowRunResponse(run_id=request.run_id, status=RunStatus.FAILED, provider=provider.name,
                               model=provider.model, error_code=code, error_message=message[:1000])
