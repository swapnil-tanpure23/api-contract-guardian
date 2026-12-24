"""Compares one response with what the test expects. Pure: no I/O."""

import json
from typing import Any

from jsonschema import Draft202012Validator

MAX_SCHEMA_ERRORS = 5


def status_matches(expected: list[str], status: int) -> bool:
    s = str(status)
    return any(e == s or (len(e) == 3 and e.upper().endswith("XX") and e[0] == s[0]) for e in expected)


def evaluate(expect: dict[str, Any], status: int, content_type: str, body: bytes) -> dict[str, Any]:
    """Returns status, reason and the assertions behind them."""
    assertions = [_assertion("status", status_matches(expect["statuses"], status),
                             f"expected {' or '.join(expect['statuses'])}, received {status}")]
    if assertions[0]["outcome"] == "FAILED":
        return {"status": "FAILED", "reason": "STATUS", "assertions": assertions}
    bodies = expect.get("bodies") or {}
    check = bodies.get(str(status)) or bodies.get(f"{str(status)[0]}XX") or bodies.get(f"{str(status)[0]}xx")
    if check is None:
        return {"status": "PASSED", "assertions": assertions}

    media = content_type.split(";")[0].strip().lower()
    is_json = media == "application/json" or media.endswith("+json")
    assertions.append(_assertion("content type", is_json, f"expected JSON, received {media or 'none'}"))
    if not is_json:
        return {"status": "FAILED", "reason": "CONTENT_TYPE", "assertions": assertions}
    try:
        value = json.loads(body)
    except (ValueError, RecursionError):
        assertions.append(_assertion("body", False, "the body is not valid JSON"))
        return {"status": "FAILED", "reason": "BODY", "assertions": assertions}

    errors = []
    for error in Draft202012Validator(check["schema"]).iter_errors(value):
        errors.append(f"{error.json_path}: {error.message[:200]}")
        if len(errors) == MAX_SCHEMA_ERRORS:
            break
    assertions.append(_assertion("body matches the base contract", not errors, "; ".join(errors) or "all fields match"))
    for path in check.get("present") or []:
        assertions.append(_present(value, path))
    outcomes = {a["outcome"] for a in assertions}
    if "FAILED" in outcomes:
        return {"status": "FAILED", "reason": "SCHEMA" if errors else "PROPERTY_MISSING", "assertions": assertions}
    if "NOT_CHECKED" in outcomes:
        return {"status": "SKIPPED", "reason": "NOTHING_TO_CHECK",
                "message": "The response held no data to check every field against", "assertions": assertions}
    return {"status": "PASSED", "assertions": assertions}


def _present(value: Any, path: list[str]) -> dict[str, str]:
    """An optional field may be absent from some objects, but not from all of them."""
    parents = [value]
    for segment in path[:-1]:
        found: list[Any] = []
        for p in parents:
            if segment == "*" and isinstance(p, list):
                found.extend(p)
            elif isinstance(p, dict) and segment in p:
                found.append(p[segment])
        parents = found
    objects = [p for p in parents if isinstance(p, dict)]
    name = "$" + "".join("[*]" if s == "*" else f".{s}" for s in path)
    if not objects:
        return {"name": f"{name} is still returned", "outcome": "NOT_CHECKED", "detail": "no object to look at"}
    count = sum(path[-1] in o for o in objects)
    return _assertion(f"{name} is still returned", count > 0, f"found in {count} of {len(objects)} objects")


def _assertion(name: str, ok: bool, detail: str) -> dict[str, str]:
    return {"name": name[:100], "outcome": "PASSED" if ok else "FAILED", "detail": detail[:500]}
