"""Claims runs, executes each in a child process with a deadline, and reports the results."""

import json
import logging
import os
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

from . import VERSION
from .config import Config

log = logging.getLogger("test_runner")
MAX_OUTPUT_BYTES = 8_000_000


class BackendError(Exception):
    def __init__(self, message: str, status: int | None = None) -> None:
        super().__init__(message)
        self.status = status


class Backend:
    def __init__(self, config: Config) -> None:
        self._base = f"{config.backend_url}/internal/v1/test-runner"
        self._token = config.token

    def claim(self, runner_id: str, isolation: str) -> dict[str, Any] | None:
        return self._post("/claim", {"runnerId": runner_id, "version": VERSION, "isolation": isolation})

    def heartbeat(self, run_id: str, lease: str) -> bool:
        return bool((self._post(f"/runs/{run_id}/heartbeat", {}, lease) or {}).get("active"))

    def results(self, run_id: str, lease: str, results: list[dict[str, Any]], duration_ms: int) -> None:
        self._post(f"/runs/{run_id}/results", {"results": results, "durationMs": duration_ms}, lease)

    def _post(self, path: str, body: dict[str, Any], lease: str | None = None) -> dict[str, Any] | None:
        headers = {"Content-Type": "application/json", "X-Runner-Token": self._token}
        if lease:
            headers["X-Run-Lease"] = lease
        # The scheme was checked when the configuration was loaded.
        request = urllib.request.Request(self._base + path, json.dumps(body).encode(), headers)  # noqa: S310
        try:
            with urllib.request.urlopen(request, timeout=15) as response:  # noqa: S310
                data = response.read()
                return json.loads(data) if data else None
        except urllib.error.HTTPError as e:
            raise BackendError(f"backend answered {e.code}", e.code) from None
        except (OSError, ValueError) as e:
            raise BackendError(f"backend not reachable: {type(e).__name__}") from None


class Supervisor:
    def __init__(self, config: Config, isolation: str, backend: Backend | None = None) -> None:
        self._config = config
        self._isolation = isolation
        self._backend = backend or Backend(config)
        self.stop = threading.Event()

    def serve(self) -> None:
        delay = self._config.poll_seconds
        while not self.stop.is_set():
            try:
                worked = self.run_once()
                delay = 0 if worked else self._config.poll_seconds
            except BackendError as e:
                log.warning("could not claim a run: %s", e)
                delay = min(max(delay, 1) * 2, 30)
            self.stop.wait(delay)

    def run_once(self) -> bool:
        job = self._backend.claim(self._config.runner_id, self._isolation)
        if job is None:
            return False
        run_id, lease = job["runId"], job["lease"]
        log.info("run %s: %d tests", run_id, len(job["tests"]))
        started = time.monotonic()
        results = self.execute(job)
        if results is None:
            log.info("run %s: stopped, it is no longer active", run_id)
            return True
        self._report(run_id, lease, results, round((time.monotonic() - started) * 1000))
        return True

    def execute(self, job: dict[str, Any]) -> list[dict[str, Any]] | None:
        """Results for every test handed out, or None when the backend ended the run meanwhile."""
        child_job = {
            "baseUrl": job["baseUrl"],
            "tests": job["tests"],
            "requestTimeoutSeconds": job["requestTimeoutSeconds"],
            "runTimeoutSeconds": job["runTimeoutSeconds"],
            "allowedHosts": self._config.allowed_hosts,
            "allowPrivate": self._config.allow_private,
            "credentials": self._credentials(job["baseUrl"]),
        }
        # Only what Windows needs to open sockets; nothing of this process's environment.
        env = {k: os.environ[k] for k in ("SYSTEMROOT",) if k in os.environ}
        child = subprocess.Popen(  # noqa: S603 - fixed command
            [sys.executable, "-m", "test_runner.worker"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL, env=env, cwd=Path(__file__).resolve().parent.parent)
        lines: list[bytes] = []
        reader = threading.Thread(target=_collect, args=(child, json.dumps(child_job).encode(), lines), daemon=True)
        reader.start()
        ended = self._watch(child, job)
        reader.join(timeout=5)
        return None if ended == "INACTIVE" else _complete(job["tests"], lines, ended)

    def _watch(self, child: subprocess.Popen, job: dict[str, Any]) -> str:
        """Waits for the child. Returns why the tests without a result have none."""
        deadline = time.monotonic() + job["runTimeoutSeconds"]
        interval = max(0.2, job["leaseSeconds"] / 4)
        next_beat = time.monotonic() + interval
        reason = "RUNNER_CRASHED"
        while child.poll() is None:
            if self.stop.is_set():
                reason = "RUNNER_STOPPED"
            elif time.monotonic() > deadline:
                reason = "TIMEOUT"
            elif time.monotonic() > next_beat:
                next_beat = time.monotonic() + interval
                try:
                    if not self._backend.heartbeat(job["runId"], job["lease"]):
                        reason = "INACTIVE"
                except BackendError as e:
                    log.warning("heartbeat failed: %s", e)  # the lease outlives a few of these
            if reason != "RUNNER_CRASHED":
                child.kill()
                child.wait()
                return reason
            time.sleep(0.05)
        return reason

    def _credentials(self, base_url: str) -> dict[str, str]:
        parts = urlsplit(base_url)
        return dict(self._config.target_headers.get(f"{parts.scheme}://{parts.netloc}".lower(), {}))

    def _report(self, run_id: str, lease: str, results: list[dict[str, Any]], duration_ms: int) -> None:
        for attempt in range(5):
            try:
                self._backend.results(run_id, lease, results, duration_ms)
                log.info("run %s: reported", run_id)
                return
            except BackendError as e:
                # A 4xx is final: the results were already stored, or the run ended.
                if e.status is not None and e.status < 500:
                    log.warning("run %s: results not accepted: %s", run_id, e)
                    return
                log.warning("run %s: could not report: %s", run_id, e)
                time.sleep(2**attempt)
        log.error("run %s: giving up; the backend will end it", run_id)


def _collect(child: subprocess.Popen, job: bytes, lines: list[bytes]) -> None:
    try:
        child.stdin.write(job)
        child.stdin.close()
        size = 0
        for line in child.stdout:
            size += len(line)
            if size > MAX_OUTPUT_BYTES:
                child.kill()
                return
            lines.append(line)
    except OSError:
        pass  # the child ended early; the tests it did not reach are reported as errors


def _complete(tests: list[dict[str, Any]], lines: list[bytes], reason: str) -> list[dict[str, Any]]:
    found: dict[str, dict[str, Any]] = {}
    for line in lines:
        try:
            result = json.loads(line)
            found[result["id"]] = result
        except (ValueError, KeyError, TypeError):
            continue  # a line cut off by the kill
    message = {"TIMEOUT": "The run reached its time limit", "RUNNER_STOPPED": "The runner was shut down"}.get(
        reason, "The test process ended unexpectedly")
    return [found.get(t["id"]) or {"id": t["id"], "status": "ERROR", "reason": reason, "message": message,
                                   "assertions": []} for t in tests]
