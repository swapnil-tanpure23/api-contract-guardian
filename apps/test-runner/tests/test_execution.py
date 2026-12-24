"""Real child processes against a real local HTTP server; only the backend is faked."""

import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

from test_runner.config import Config
from test_runner.supervisor import BackendError, Supervisor

SECRET = "s3cret-credential-value"


class Service(BaseHTTPRequestHandler):
    seen: list = []

    def do_GET(self):
        Service.seen.append((self.path, dict(self.headers)))
        if self.path == "/v1/slow":
            time.sleep(3)
        if self.path == "/v1/redirect":
            self.send_response(302)
            self.send_header("Location", "/v1/ok")
            self.end_headers()
            return
        body = {"/v1/ok": b'{"id": "1"}', "/v1/echo": json.dumps({"got": self.headers.get("Authorization")}).encode(),
                "/v1/big": b"x" * 1_100_000}.get(self.path, b"{}")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except OSError:
            pass

    def do_POST(self):
        size = int(self.headers["Content-Length"])
        Service.seen.append((self.path, json.loads(self.rfile.read(size))))
        self.send_response(204)
        self.end_headers()

    def log_message(self, *args):
        pass


class FakeBackend:
    def __init__(self, job=None, active=True):
        self.job, self.active, self.reported, self.failures = job, active, None, 0

    def claim(self, runner_id, isolation):
        job, self.job = self.job, None
        return job

    def heartbeat(self, run_id, lease):
        return self.active

    def results(self, run_id, lease, results, duration_ms):
        if self.failures:
            self.failures -= 1
            raise BackendError("down", 503)
        self.reported = {r["id"]: r for r in results}


@pytest.fixture
def server():
    Service.seen = []
    http = ThreadingHTTPServer(("127.0.0.1", 0), Service)
    threading.Thread(target=http.serve_forever, daemon=True).start()
    yield f"127.0.0.1:{http.server_port}"
    http.shutdown()


def case(id_, path, statuses=("200",), schema=None, **over):
    bodies = {"200": {"schema": schema, "present": []}} if schema else {}
    return {"id": id_, "method": "GET", "path": path, "headers": {}, "sendCredentials": False,
            "expect": {"statuses": list(statuses), "bodies": bodies}} | over


def run(host, tests, *, backend=None, allowed=None, private=True, headers=None, run_timeout=20, request_timeout=5,
        lease=60):
    config = Config("http://unused", "runner-token", "r1", (allowed or host,), private, True, 0.1,
                    {f"http://{host}": headers} if headers else {})
    backend = backend or FakeBackend()
    backend.job = {"runId": "run", "lease": "lease", "baseUrl": f"http://{host}/v1", "leaseSeconds": lease,
                   "runTimeoutSeconds": run_timeout, "requestTimeoutSeconds": request_timeout, "tests": tests}
    assert Supervisor(config, "none", backend).run_once()
    return backend.reported


def test_requests_are_sent_and_judged(server):
    post = {"method": "POST", "contentType": "application/json", "body": {"amount": 1}}
    out = run(server, [case("T1", "/ok", schema={"required": ["id"]}), case("T2", "/ok", schema={"required": ["no"]}),
                       case("T3", "/items", statuses=["204"], **post), case("T4", "/redirect")])
    assert [out[t]["status"] for t in ("T1", "T2", "T3", "T4")] == ["PASSED", "FAILED", "PASSED", "FAILED"]
    assert out["T1"]["httpStatus"] == 200 and "bodyExcerpt" not in out["T1"]
    assert out["T2"]["bodyExcerpt"] == '{"id": "1"}'
    assert ("/v1/items", {"amount": 1}) in Service.seen
    assert out["T4"]["httpStatus"] == 302, "redirects are reported, not followed"


def test_credentials_reach_only_the_tests_that_need_them_and_never_the_report(server):
    out = run(server, [case("T1", "/echo", statuses=["500"], sendCredentials=True), case("T2", "/ok")],
              headers={"Authorization": f"Bearer {SECRET}"})
    assert Service.seen[0][1]["Authorization"] == f"Bearer {SECRET}"
    assert "Authorization" not in Service.seen[1][1]
    assert SECRET not in json.dumps(out) and "[REDACTED]" in out["T1"]["bodyExcerpt"]
    missing = run(server, [case("T1", "/ok", sendCredentials=True)])
    assert (missing["T1"]["status"], missing["T1"]["reason"]) == ("SKIPPED", "NO_CREDENTIALS")


def test_a_target_outside_the_allowlist_gets_no_request(server):
    for kwargs in ({"allowed": "other.test"}, {"private": False}):
        out = run(server, [case("T1", "/ok")], **kwargs)
        assert (out["T1"]["status"], out["T1"]["reason"]) == ("ERROR", "TARGET_NOT_ALLOWED")
    assert Service.seen == []


def test_slow_and_oversized_answers_are_errors(server):
    out = run(server, [case("T1", "/slow"), case("T2", "/big"), case("T3", "/ok", headers={"Host": "evil.test"})],
              request_timeout=1)
    assert [out[t]["reason"] for t in ("T1", "T2", "T3")] == ["TIMEOUT", "RESPONSE_TOO_LARGE", "INVALID_HEADER"]


def test_the_run_deadline_keeps_finished_results(server):
    out = run(server, [case("T1", "/ok"), case("T2", "/slow"), case("T3", "/ok")], run_timeout=2)
    assert [(out[t]["status"], out[t].get("reason")) for t in ("T1", "T2", "T3")] == [
        ("PASSED", None), ("ERROR", "TIMEOUT"), ("ERROR", "TIMEOUT")]


def test_a_cancelled_run_stops_and_reports_nothing(server):
    backend = FakeBackend(active=False)
    started = time.monotonic()
    assert run(server, [case("T1", "/slow")], backend=backend, lease=1) is None
    assert time.monotonic() - started < 2.5


def test_reporting_is_retried(server):
    backend = FakeBackend()
    backend.failures = 1
    assert run(server, [case("T1", "/ok")], backend=backend)["T1"]["status"] == "PASSED"


def test_the_child_does_not_inherit_the_environment(server, monkeypatch):
    import subprocess

    monkeypatch.setitem(os.environ, "TEST_RUNNER_TOKEN", "runner-token")
    captured = {}
    real = subprocess.Popen

    def spy(*args, **kwargs):
        captured.update(kwargs)
        return real(*args, **kwargs)

    monkeypatch.setattr("test_runner.supervisor.subprocess.Popen", spy)
    run(server, [case("T1", "/ok")])
    assert set(captured["env"]) <= {"SYSTEMROOT"}
