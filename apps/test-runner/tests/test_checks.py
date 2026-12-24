from test_runner.checks import evaluate, status_matches

SCHEMA = {"type": "array", "items": {"type": "object", "required": ["id"], "properties": {
    "id": {"type": "string"}, "status": {"type": "string", "enum": ["PENDING", "SETTLED"]}}}}
EXPECT = {"statuses": ["200"], "bodies": {"200": {"schema": SCHEMA, "present": [["*", "legacyStatus"]]}}}


def check(body: bytes, status: int = 200, media: str = "application/json", expect: dict = EXPECT) -> tuple:
    r = evaluate(expect, status, media, body)
    return r["status"], r.get("reason")


def test_a_matching_response_passes():
    assert check(b'[{"id": "1", "legacyStatus": "x"}, {"id": "2"}]') == ("PASSED", None)
    assert check(b'[{"id": "1", "legacyStatus": "x"}]', media="application/hal+json; charset=utf-8")[0] == "PASSED"


def test_each_difference_fails_with_its_reason():
    assert check(b"", status=404) == ("FAILED", "STATUS")
    assert check(b"<html>", media="text/html") == ("FAILED", "CONTENT_TYPE")
    assert check(b"[{") == ("FAILED", "BODY")
    assert check(b"[" * 200_000) == ("FAILED", "BODY")
    assert check(b'[{"id": 1, "legacyStatus": "x"}]') == ("FAILED", "SCHEMA")
    assert check(b'[{"id": "1", "status": "REFUNDED", "legacyStatus": "x"}]') == ("FAILED", "SCHEMA")
    assert check(b'[{"id": "1"}]') == ("FAILED", "PROPERTY_MISSING")


def test_an_empty_list_decides_nothing_and_does_not_pass():
    assert check(b"[]") == ("SKIPPED", "NOTHING_TO_CHECK")


def test_status_ranges():
    assert status_matches(["2XX"], 204) and status_matches(["400", "422"], 422)
    assert not status_matches(["2XX", "404"], 500)
    assert check(b"{}", 201, expect={"statuses": ["2XX"], "bodies": {"2XX": {"schema": {"required": ["id"]}}}})[
        1] == "SCHEMA"
