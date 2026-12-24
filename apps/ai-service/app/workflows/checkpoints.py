"""LangGraph checkpoints stored in the backend, so a run survives this process (ADR 0010).

LangGraph's in-memory saver does the bookkeeping; after every step its latest checkpoint is written
to the backend as JSON (base64 blobs, never pickle). The version makes concurrent attempts
of one run conflict instead of overwriting each other.
"""

import asyncio
import base64
import json
from typing import Any, Protocol

import httpx
from langgraph.checkpoint.memory import InMemorySaver
from langgraph.checkpoint.serde.jsonplus import JsonPlusSerializer

FORMAT = 1


class CheckpointError(Exception):
    """The checkpoint could not be loaded or saved. The run must stop: it could not resume safely."""

    def __init__(self, code: str, transient: bool) -> None:
        super().__init__(code)
        self.code = code
        self.transient = transient


class CheckpointStore(Protocol):
    async def load(self) -> tuple[int, str | None]: ...

    async def save(self, expected_version: int, data: str) -> int: ...


class BackendCheckpointStore:
    def __init__(self, client: httpx.AsyncClient, base_url: str, run_id: str, token: str, capability: str,
                 backoff_seconds: float = 0.5) -> None:
        self._client = client
        self._url = f"{base_url.rstrip('/')}/internal/v1/workflows/{run_id}/checkpoint"
        self._headers = {"X-Internal-Token": token, "X-Workflow-Capability": capability}
        self._backoff = backoff_seconds

    async def load(self) -> tuple[int, str | None]:
        body = await self._request("GET", None)
        return int(body["version"]), body.get("data")

    async def save(self, expected_version: int, data: str) -> int:
        body = await self._request("PUT", {"expectedVersion": expected_version, "data": data})
        return int(body["version"])

    async def _request(self, method: str, payload: dict | None) -> dict:
        # Only loads are repeated: a save whose answer was lost may have been stored already.
        attempts = 3 if method == "GET" else 1
        for attempt in range(1, attempts + 1):
            try:
                response = await self._client.request(method, self._url, json=payload, headers=self._headers)
            except httpx.TransportError as exc:
                if attempt == attempts:
                    raise CheckpointError("CHECKPOINT_UNAVAILABLE", True) from exc
            else:
                if response.status_code == 200:
                    return response.json()
                if response.status_code < 500:
                    raise CheckpointError(_code(response), False)
                if attempt == attempts:
                    raise CheckpointError("CHECKPOINT_UNAVAILABLE", True)
            await asyncio.sleep(self._backoff * attempt)
        raise AssertionError("unreachable")


def _code(response: httpx.Response) -> str:
    try:
        return str(response.json()["error"]["code"])[:64]
    except (ValueError, KeyError, TypeError):
        return "CHECKPOINT_REJECTED"


class BackendSaver(InMemorySaver):
    """One saver per run and attempt; ``thread_id`` is the run ID."""

    def __init__(self, store: CheckpointStore, thread_id: str) -> None:
        # None = LangGraph's built-in allowlist of safe types; nothing else is ever instantiated.
        super().__init__(serde=JsonPlusSerializer(allowed_msgpack_modules=None))
        self._store = store
        self._thread = thread_id
        self._version = 0
        self._saved: str | None = None

    async def load(self) -> bool:
        """Restores the last checkpoint; returns whether there was one."""
        self._version, data = await self._store.load()
        if data is None:
            return False
        try:
            self._restore(json.loads(data))
        except (ValueError, KeyError, TypeError) as exc:
            raise CheckpointError("CHECKPOINT_UNREADABLE", False) from exc
        self._saved = data
        return True

    async def aput(self, config: Any, checkpoint: Any, metadata: Any, new_versions: Any) -> Any:
        result = await super().aput(config, checkpoint, metadata, new_versions)
        await self.flush()
        return result

    async def flush(self) -> None:
        """Also called when the graph stops: an interrupt is a write, not a new checkpoint."""
        data = self._dump()
        if data == self._saved:
            return
        self._version = await self._store.save(self._version, data)
        self._saved = data

    def _dump(self) -> str:
        """The latest checkpoint per namespace with the blobs and writes it needs; history is dropped."""
        checkpoints, writes, blobs = [], [], []
        for ns, by_id in self.storage[self._thread].items():
            if not by_id:
                continue
            cid = max(by_id)
            saved, metadata, _parent = by_id[cid]
            checkpoints.append({"ns": ns, "id": cid, "checkpoint": _enc(saved), "metadata": _enc(metadata)})
            for (task, idx), (_, channel, value, path) in self.writes.get((self._thread, ns, cid), {}).items():
                writes.append({"ns": ns, "id": cid, "task": task, "idx": idx, "channel": channel,
                               "value": _enc(value), "path": path})
            for channel, version in self.serde.loads_typed(saved)["channel_versions"].items():
                blob = self.blobs.get((self._thread, ns, channel, version))
                if blob is not None:
                    blobs.append({"ns": ns, "channel": channel, "version": version, "value": _enc(blob)})
        return json.dumps({"format": FORMAT, "checkpoints": checkpoints, "writes": writes, "blobs": blobs},
                          separators=(",", ":"))

    def _restore(self, data: dict) -> None:
        if data["format"] != FORMAT:
            raise ValueError("unknown checkpoint format")
        for c in data["checkpoints"]:
            self.storage[self._thread][c["ns"]][c["id"]] = (_dec(c["checkpoint"]), _dec(c["metadata"]), None)
        for w in data["writes"]:
            self.writes[(self._thread, w["ns"], w["id"])][(w["task"], w["idx"])] = (
                w["task"], w["channel"], _dec(w["value"]), w["path"])
        for b in data["blobs"]:
            self.blobs[(self._thread, b["ns"], b["channel"], b["version"])] = _dec(b["value"])


def _enc(value: tuple[str, bytes]) -> list[str]:
    return [value[0], base64.b64encode(value[1]).decode()]


def _dec(value: list[str]) -> tuple[str, bytes]:
    return value[0], base64.b64decode(value[1], validate=True)
