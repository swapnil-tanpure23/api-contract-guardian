"""The workflow's only way to reach platform data: MCP tools, with an allowlist and bounded retries.

The allowlist here is a second check; the backend gateway enforces its own (ADR 0010).
"""

import asyncio
import json
import logging
import re
from typing import Any, Protocol

from mcp import Client

log = logging.getLogger(__name__)

READ_TOOLS = frozenset({
    "get_analysis", "get_findings", "get_consumer_impact", "get_pull_request", "get_explanations",
    "get_explanation_context", "generate_test_plan",
})
# Repeating it returns the same request, so it is as safe to retry as a read.
IDEMPOTENT_TOOLS = READ_TOOLS | {"request_pr_comment_approval"}
ALLOWED_TOOLS = IDEMPOTENT_TOOLS | {"post_pr_comment"}
TRANSIENT = frozenset({"GATEWAY_TIMEOUT", "GATEWAY_UNREACHABLE", "GATEWAY_ERROR", "TIMEOUT", "INTERNAL_ERROR",
                       "MCP_UNAVAILABLE"})
MAX_OUTPUT_CHARS = 2_000_000
_CODE = re.compile(r"\b([A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*): ")


class ToolCallError(Exception):
    def __init__(self, tool: str, code: str) -> None:
        super().__init__(f"{tool} failed with {code}")
        self.tool = tool
        self.code = code

    @property
    def transient(self) -> bool:
        return self.code in TRANSIENT


class ToolCaller(Protocol):
    async def call(self, tool: str, **arguments: Any) -> dict[str, Any]: ...


class McpTools:
    def __init__(self, client: Client, timeout_seconds: float, max_retries: int = 2,
                 backoff_seconds: float = 0.5) -> None:
        self._client = client
        self._timeout = timeout_seconds
        self._max_retries = max_retries
        self._backoff = backoff_seconds

    async def call(self, tool: str, **arguments: Any) -> dict[str, Any]:
        if tool not in ALLOWED_TOOLS:
            raise ToolCallError(tool, "TOOL_NOT_ALLOWED")
        attempts = 1 + (self._max_retries if tool in IDEMPOTENT_TOOLS else 0)
        for attempt in range(1, attempts + 1):
            try:
                return await self._once(tool, arguments)
            except ToolCallError as exc:
                log.warning("tool call failed tool=%s code=%s attempt=%d", tool, exc.code, attempt)
                if not exc.transient or attempt == attempts:
                    raise
                await asyncio.sleep(self._backoff * 2 ** (attempt - 1))
        raise AssertionError("unreachable")

    async def _once(self, tool: str, arguments: dict[str, Any]) -> dict[str, Any]:
        try:
            async with asyncio.timeout(self._timeout):
                result = await self._client.call_tool(tool, arguments)
        except TimeoutError as exc:
            raise ToolCallError(tool, "GATEWAY_TIMEOUT") from exc
        except Exception as exc:  # transport and protocol errors of the MCP client
            log.warning("mcp transport error tool=%s type=%s", tool, type(exc).__name__)
            raise ToolCallError(tool, "MCP_UNAVAILABLE") from exc
        if result.is_error:
            text = " ".join(getattr(c, "text", "") for c in result.content)
            match = _CODE.search(text)
            raise ToolCallError(tool, match.group(1) if match else "TOOL_REJECTED")
        output = result.structured_content
        if not isinstance(output, dict):
            raise ToolCallError(tool, "MALFORMED_OUTPUT")
        if len(json.dumps(output)) > MAX_OUTPUT_CHARS:
            raise ToolCallError(tool, "OUTPUT_TOO_LARGE")
        return output
