"""LLM provider port and adapters. The rest of the service depends only on `LlmProvider`."""

import asyncio
import json
import logging
from typing import Protocol

import httpx

from app.prompts import EXPLAIN_FINDINGS, PromptTask

log = logging.getLogger(__name__)


class ProviderError(Exception):
    """Any provider failure: timeout, HTTP error, unparseable output."""


class LlmProvider(Protocol):
    name: str
    model: str | None

    async def complete_json(self, user_message: str, task: PromptTask = EXPLAIN_FINDINGS) -> dict: ...


class EmbeddingProvider(Protocol):
    model: str

    async def embed(self, texts: list[str]) -> list[list[float]]: ...


class OpenAIEmbeddings:
    """OpenAI-compatible /embeddings. Bounded like the chat adapter: timeout and transient-only retries."""

    def __init__(self, api_key: str, model: str, base_url: str, timeout_seconds: float, max_retries: int,
                 client: httpx.AsyncClient | None = None) -> None:
        self.model = model
        self._api_key = api_key
        self._url = base_url.rstrip("/") + "/embeddings"
        self._max_retries = max_retries
        self._client = client or httpx.AsyncClient(timeout=httpx.Timeout(timeout_seconds))

    async def embed(self, texts: list[str]) -> list[list[float]]:
        headers = {"Authorization": f"Bearer {self._api_key}"}
        last_error: Exception | None = None
        for attempt in range(self._max_retries + 1):
            try:
                response = await self._client.post(self._url, json={"model": self.model, "input": texts},
                                                   headers=headers)
                if response.status_code == 429 or response.status_code >= 500:
                    raise ProviderError(f"transient HTTP {response.status_code}")
                if response.status_code >= 400:
                    raise ProviderError(f"HTTP {response.status_code}")
                data = sorted(response.json()["data"], key=lambda d: d["index"])
                vectors = [[float(x) for x in d["embedding"]] for d in data]
                if len(vectors) != len(texts) or len({len(v) for v in vectors}) != 1:
                    raise ProviderError("malformed embedding response")
                return vectors
            except (httpx.TimeoutException, httpx.TransportError) as exc:
                last_error = ProviderError(type(exc).__name__)
            except ProviderError as exc:
                last_error = exc
                if not str(exc).startswith("transient"):
                    break
            except (KeyError, IndexError, TypeError, ValueError) as exc:
                raise ProviderError("malformed embedding response") from exc
            if attempt < self._max_retries:
                await asyncio.sleep(0.5 * (2**attempt))
        raise last_error or ProviderError("unknown provider failure")


class DisabledProvider:
    """Used when AI_PROVIDER=none. Always raises so the caller takes the deterministic fallback."""

    name = "none"
    model = None

    async def complete_json(self, user_message: str, task: PromptTask = EXPLAIN_FINDINGS) -> dict:
        raise ProviderError("AI provider disabled")


class OpenAIProvider:
    """OpenAI Chat Completions with strict JSON-schema structured output.

    Bounded: per-call timeout, at most `max_retries` retries with exponential backoff, and only
    on transient errors (timeouts, 429, 5xx).
    """

    name = "openai"

    def __init__(self, api_key: str, model: str, base_url: str, timeout_seconds: float, max_retries: int,
                 client: httpx.AsyncClient | None = None) -> None:
        self.model = model
        self._api_key = api_key
        self._url = base_url.rstrip("/") + "/chat/completions"
        self._max_retries = max_retries
        self._client = client or httpx.AsyncClient(timeout=httpx.Timeout(timeout_seconds))

    async def complete_json(self, user_message: str, task: PromptTask = EXPLAIN_FINDINGS) -> dict:
        body = {
            "model": self.model,
            "temperature": 0,
            "messages": [
                {"role": "system", "content": task.system_prompt},
                {"role": "user", "content": user_message},
            ],
            "response_format": {
                "type": "json_schema",
                "json_schema": {"name": task.name, "strict": True, "schema": task.output_schema},
            },
        }
        headers = {"Authorization": f"Bearer {self._api_key}"}
        last_error: Exception | None = None
        for attempt in range(self._max_retries + 1):
            try:
                response = await self._client.post(self._url, json=body, headers=headers)
                if response.status_code == 429 or response.status_code >= 500:
                    raise ProviderError(f"transient HTTP {response.status_code}")
                if response.status_code >= 400:
                    # Not retryable; do not echo the body (may contain request details).
                    raise ProviderError(f"HTTP {response.status_code}")
                content = response.json()["choices"][0]["message"]["content"]
                return json.loads(content)
            except (httpx.TimeoutException, httpx.TransportError) as exc:
                last_error = ProviderError(f"{type(exc).__name__}")
            except ProviderError as exc:
                last_error = exc
                if not str(exc).startswith("transient"):
                    break
            except (KeyError, IndexError, ValueError) as exc:
                raise ProviderError("malformed provider response") from exc
            if attempt < self._max_retries:
                await asyncio.sleep(0.5 * (2**attempt))
        raise last_error or ProviderError("unknown provider failure")
