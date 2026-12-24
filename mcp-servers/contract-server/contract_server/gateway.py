"""Client for the backend's tool gateway (ADR 0010). The gateway makes every authorization decision."""

import json
from typing import Any

import httpx2

SERVER_NAME = "contract-server"
MAX_RESPONSE_BYTES = 2_000_000


class GatewayError(Exception):
    """A refused or failed tool call. ``code`` is stable and safe to show to the agent."""

    def __init__(self, code: str, message: str) -> None:
        super().__init__(f"{code}: {message}")
        self.code = code


class Gateway:
    def __init__(self, base_url: str, token: str, timeout_seconds: float,
                 client: httpx2.AsyncClient | None = None) -> None:
        self._base = base_url.rstrip("/")
        self._token = token
        self._client = client or httpx2.AsyncClient(timeout=timeout_seconds)

    async def call(self, tool: str, arguments: dict[str, Any], capability: str | None) -> dict[str, Any]:
        """Not retried here: the workflow decides what is safe to repeat."""
        if not capability:
            raise GatewayError("CAPABILITY_INVALID", "Missing X-Workflow-Capability header")
        try:
            response = await self._client.post(
                f"{self._base}/internal/v1/tools/{tool}",
                json={k: v for k, v in arguments.items() if v is not None},
                headers={"X-Internal-Token": self._token, "X-Workflow-Capability": capability,
                         "X-Tool-Server": SERVER_NAME},
            )
        except httpx2.TimeoutException as exc:
            raise GatewayError("GATEWAY_TIMEOUT", "The tool gateway did not answer in time") from exc
        except httpx2.TransportError as exc:
            raise GatewayError("GATEWAY_UNREACHABLE", "The tool gateway is unreachable") from exc
        if len(response.content) > MAX_RESPONSE_BYTES:
            raise GatewayError("OUTPUT_TOO_LARGE", "The tool gateway's response is too large")
        try:
            body = response.json()
        except (json.JSONDecodeError, UnicodeDecodeError) as exc:
            raise GatewayError("GATEWAY_ERROR", f"Unreadable response (HTTP {response.status_code})") from exc
        if response.status_code != 200:
            error = body.get("error") if isinstance(body, dict) else None
            if isinstance(error, dict):
                raise GatewayError(str(error.get("code", "GATEWAY_ERROR")), str(error.get("message", "")))
            raise GatewayError("GATEWAY_ERROR", f"HTTP {response.status_code}")
        output = body.get("output") if isinstance(body, dict) else None
        if not isinstance(output, dict):
            raise GatewayError("GATEWAY_ERROR", "Malformed response")
        return output
