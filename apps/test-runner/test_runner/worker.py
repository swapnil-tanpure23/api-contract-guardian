"""Child process: sends the requests of one run. Job JSON on stdin, one result per line on stdout.

It starts with an empty environment and never learns the runner's token.
"""

import http.client
import json
import ssl
import sys
import time
from typing import Any

from .checks import evaluate
from .egress import Target, TargetNotAllowed

MAX_BODY_BYTES = 1_000_000
EXCERPT_CHARS = 2000
# Set by this client; a test must not be able to change how the request is framed or routed.
FORBIDDEN_HEADERS = {"host", "content-length", "transfer-encoding", "connection", "upgrade", "te", "trailer", "expect"}


class BodyTooLarge(Exception):
    pass


def limit_resources(seconds: int) -> None:
    """A second line of defence inside the container. Not available on Windows."""
    if sys.platform == "win32":
        return
    import resource

    for name, value in (("RLIMIT_AS", 512 * 1024 * 1024), ("RLIMIT_CPU", seconds), ("RLIMIT_FSIZE", 0),
                        ("RLIMIT_NOFILE", 64), ("RLIMIT_CORE", 0)):
        kind = getattr(resource, name)
        hard = resource.getrlimit(kind)[1]
        limit = value if hard == resource.RLIM_INFINITY else min(value, hard)
        resource.setrlimit(kind, (limit, limit))


def run_test(test: dict[str, Any], target: Target, credentials: dict[str, str], timeout: float) -> dict[str, Any]:
    if test["sendCredentials"] and not credentials:
        return _result(test, "SKIPPED", "NO_CREDENTIALS", "This runner has no credentials for the target")
    headers = dict(test.get("headers") or {})
    if any(name.lower() in FORBIDDEN_HEADERS for name in headers):
        return _result(test, "SKIPPED", "INVALID_HEADER", "A header parameter cannot be sent safely")
    headers |= {"Accept": "application/json", "Accept-Encoding": "identity",
                "User-Agent": "api-contract-guardian-test-runner"}
    if test["sendCredentials"]:
        headers |= credentials
    payload = None
    if test.get("contentType"):
        payload = json.dumps(test.get("body")).encode()
        headers["Content-Type"] = test["contentType"]
    started = time.monotonic()
    connection = target.connect(timeout)
    try:
        # http.client never follows redirects.
        connection.request(test["method"], target.prefix + test["path"], body=payload, headers=headers)
        response = connection.getresponse()
        body = _read(response, started + timeout)
    except (TimeoutError, OSError, http.client.HTTPException, ValueError, BodyTooLarge) as e:
        reason, message = _explain(e)
        return _result(test, "ERROR", reason, message, started)
    finally:
        connection.close()
    content_type = response.getheader("Content-Type") or ""
    result = _result(test, "ERROR", None, None, started) | evaluate(test["expect"], response.status, content_type, body)
    result |= {"httpStatus": response.status, "contentType": content_type[:200]}
    if result["status"] != "PASSED":
        result["bodyExcerpt"] = body[: EXCERPT_CHARS * 4].decode("utf-8", "replace")[:EXCERPT_CHARS]
    return result


def _read(response: http.client.HTTPResponse, deadline: float) -> bytes:
    """Bounded in size and in total time, so a server that drips bytes cannot hold the run."""
    body = bytearray()
    while chunk := response.read1(65536):
        body += chunk
        if len(body) > MAX_BODY_BYTES:
            raise BodyTooLarge
        if time.monotonic() > deadline:
            raise TimeoutError
    return bytes(body)


def _explain(error: Exception) -> tuple[str, str]:
    if isinstance(error, TimeoutError):
        return "TIMEOUT", "The target did not answer in time"
    if isinstance(error, BodyTooLarge):
        return "RESPONSE_TOO_LARGE", f"The response is over {MAX_BODY_BYTES} bytes"
    if isinstance(error, ssl.SSLError):
        return "CONNECTION", "The TLS connection failed"
    if isinstance(error, OSError):
        return "CONNECTION", "The target could not be reached"
    return "INVALID_RESPONSE", "The target did not send a valid HTTP response"


def _result(test: dict[str, Any], status: str, reason: str | None, message: str | None,
            started: float | None = None) -> dict[str, Any]:
    out: dict[str, Any] = {"id": test["id"], "status": status, "reason": reason, "message": message, "assertions": []}
    if started is not None:
        out["durationMs"] = round((time.monotonic() - started) * 1000)
    return out


def scrub(value: Any, secrets: list[str]) -> Any:
    """Removes the target's credentials if the target echoes them."""
    if isinstance(value, str):
        for secret in secrets:
            value = value.replace(secret, "[REDACTED]")
        return value
    if isinstance(value, dict):
        return {k: scrub(v, secrets) for k, v in value.items()}
    if isinstance(value, list):
        return [scrub(v, secrets) for v in value]
    return value


def secrets_of(credentials: dict[str, str]) -> list[str]:
    parts = {v for v in credentials.values()} | {v.split(" ", 1)[1] for v in credentials.values() if " " in v}
    return sorted((p for p in parts if len(p) >= 4), key=len, reverse=True)


def main() -> None:
    job = json.load(sys.stdin)
    limit_resources(job["runTimeoutSeconds"])
    credentials = job.get("credentials") or {}
    secrets = secrets_of(credentials)
    target: Target | None = None
    failure = ("", "")
    try:
        target = Target(job["baseUrl"], job["allowedHosts"], job["allowPrivate"])
    except TargetNotAllowed as e:
        failure = ("TARGET_NOT_ALLOWED", str(e))
    except (OSError, ValueError):
        failure = ("CONNECTION", "The target's host name could not be resolved")
    for test in job["tests"]:
        if target is None:
            result = _result(test, "ERROR", *failure)
        else:
            result = run_test(test, target, credentials, job["requestTimeoutSeconds"])
        print(json.dumps(scrub(result, secrets)), flush=True)


if __name__ == "__main__":
    main()
