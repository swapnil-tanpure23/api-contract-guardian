#!/usr/bin/env python3
"""Local demo: register a repository, upload base/head contracts, run an analysis, print findings.

Usage (backend running with the `local` profile, e.g. `./mvnw spring-boot:test-run`):
    python scripts/demo_analysis.py [--api http://localhost:8080] [--base FILE] [--head FILE]

Standard library only. Uses the LOCAL DEV tenant header; not for use against shared environments.
"""

import argparse
import json
import pathlib
import sys
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
DEV_ORG = "00000000-0000-0000-0000-000000000001"


def call(api: str, method: str, path: str, body: dict | None = None, ok=(200, 201, 202)) -> tuple[int, dict]:
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(api + path, data=data, method=method, headers={  # noqa: S310
        "Content-Type": "application/json", "Accept": "application/json", "X-Organization-Id": DEV_ORG})
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:  # noqa: S310 - local dev URL supplied by the user
            return resp.status, json.loads(resp.read() or b"{}")
    except urllib.error.HTTPError as e:
        payload = json.loads(e.read() or b"{}")
        if e.code in ok:
            return e.code, payload
        sys.exit(f"{method} {path} -> {e.code}: {json.dumps(payload, indent=2)}")
    except urllib.error.URLError as e:
        sys.exit(f"Cannot reach {api}: {e.reason}. Is the backend running?")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--api", default="http://localhost:8080")
    parser.add_argument("--base", default=str(ROOT / "samples/openapi/payments-v1.yaml"))
    parser.add_argument("--head", default=str(ROOT / "samples/openapi/payments-v2.yaml"))
    args = parser.parse_args()

    status, repo = call(args.api, "POST", "/api/v1/repositories", {
        "provider": "github", "owner": "acme", "name": "payments-service", "defaultBranch": "main"}, ok=(201, 409))
    if status == 409:
        repos = call(args.api, "GET", "/api/v1/repositories?size=200")[1]["items"]
        repo = next(r for r in repos if r["fullName"] == "acme/payments-service")
    print(f"repository     {repo['fullName']}  ({repo['id']})")

    status, spec = call(args.api, "POST", f"/api/v1/repositories/{repo['id']}/specifications",
                        {"specPath": "api/openapi.yaml"}, ok=(201, 409))
    if status == 409:
        spec = call(args.api, "GET", f"/api/v1/repositories/{repo['id']}/specifications")[1][0]
    print(f"specification  {spec['specPath']}  ({spec['id']})")

    snapshots = []
    for label, path, sha in (("base", args.base, "a1b2c3d"), ("head", args.head, "e4f5a6b")):
        _, snap = call(args.api, "POST", f"/api/v1/specifications/{spec['id']}/snapshots", {
            "content": pathlib.Path(path).read_text(encoding="utf-8"), "commitSha": sha, "label": label})
        snapshots.append(snap)
        print(f"{label} snapshot  {snap['contentHash'][:12]}...  {snap['operationCount']} operations")

    _, analysis = call(args.api, "POST", "/api/v1/analyses", {
        "specificationId": spec["id"], "baseSnapshotId": snapshots[0]["id"],
        "headSnapshotId": snapshots[1]["id"], "pullRequestNumber": 42})
    analysis_id = analysis["analysisId"]
    print(f"analysis       {analysis_id}  status={analysis['status']}")

    for _ in range(60):
        analysis = call(args.api, "GET", f"/api/v1/analyses/{analysis_id}")[1]
        if analysis["status"] not in ("QUEUED", "RUNNING"):
            break
        time.sleep(1)
    print(f"final status   {analysis['status']}  {analysis.get('errorCode') or ''}")
    if analysis.get("summary"):
        print("summary        " + ", ".join(f"{k}={v}" for k, v in analysis["summary"].items()))
        findings = call(args.api, "GET", f"/api/v1/analyses/{analysis_id}/findings?size=200")[1]["items"]
        for f in findings:
            operation, location = f.get("operation") or "", f.get("location") or ""
            print(f"  [{f['compatibility']:<20}] {f['ruleId']:<12} {operation:<28} {location}")
    print(f"\nDashboard: http://localhost:5173/analyses/{analysis_id}")


if __name__ == "__main__":
    main()
