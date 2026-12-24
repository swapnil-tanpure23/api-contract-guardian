#!/usr/bin/env python3
"""Local end-to-end demo of the GitHub pull-request flow, without GitHub.

Creates a real git repository with two commits (base = payments v1, head = payments v2),
registers it with the backend, sends a signed `pull_request` webhook, and waits for the PR check
that the backend would publish to GitHub.

Requires the backend running with the `local` profile, which uses the LOCAL_GIT development
client (reads `<git-root>/<owner>/<name>` instead of calling GitHub) and the local webhook secret:

    cd apps/backend && ./mvnw spring-boot:test-run
    python scripts/simulate_pr_webhook.py [--head-file FILE]

Standard library only. Uses the LOCAL DEV tenant header and secret; not for shared environments.
"""

import argparse
import hashlib
import hmac
import json
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

ROOT = pathlib.Path(__file__).resolve().parent.parent
DEV_ORG = "00000000-0000-0000-0000-000000000001"
OWNER, NAME, SPEC_PATH = "demo-gh", "payments-service", "api/openapi.yaml"
REPOSITORY_ID, INSTALLATION_ID = 900001, 1


def call(api, method, path, body=None, ok=(200, 201, 202), headers=None, raw=None):
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    h = {"Content-Type": "application/json", "Accept": "application/json", "X-Organization-Id": DEV_ORG}
    h.update(headers or {})
    req = urllib.request.Request(api + path, data=data, method=method, headers=h)  # noqa: S310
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


def _delete_read_only(function, path, _error):
    """Git marks its object files read-only, which stops Windows from deleting them."""
    os.chmod(path, stat.S_IWRITE)
    function(path)


def git(repo, *args):
    env = dict(os.environ, GIT_AUTHOR_NAME="demo", GIT_AUTHOR_EMAIL="demo@example.com",
               GIT_COMMITTER_NAME="demo", GIT_COMMITTER_EMAIL="demo@example.com")
    result = subprocess.run(  # noqa: S603 - fixed git argv, no shell
        ["git", "-C", str(repo), *args], capture_output=True, text=True, env=env, check=False)  # noqa: S607
    if result.returncode != 0:
        sys.exit(f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout.strip()


def build_repository(git_root: pathlib.Path, base_file: pathlib.Path, head_file: pathlib.Path):
    repo = git_root / OWNER / NAME
    if repo.exists():
        if not (repo / ".git").is_dir():
            sys.exit(f"{repo} exists and is not a git repository; refusing to delete it")
        shutil.rmtree(repo, onexc=_delete_read_only)
    (repo / "api").mkdir(parents=True)
    git(repo, "init", "-q", "-b", "main")
    (repo / SPEC_PATH).write_bytes(base_file.read_bytes())
    git(repo, "add", ".")
    git(repo, "commit", "-q", "-m", "Payments API v1")
    base = git(repo, "rev-parse", "HEAD")
    git(repo, "checkout", "-q", "-b", "feature/payments-v2")
    (repo / SPEC_PATH).write_bytes(head_file.read_bytes())
    git(repo, "commit", "-q", "-am", f"Payments API v2 ({time.strftime('%H:%M:%S')})", "--allow-empty")
    head = git(repo, "rev-parse", "HEAD")
    return repo, base, head


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--api", default="http://localhost:8080")
    parser.add_argument("--secret", default=os.environ.get("GITHUB_WEBHOOK_SECRET", "local-dev-webhook-secret"))
    parser.add_argument("--git-root", default=str(ROOT / "apps/backend/.data/local-git"),
                        help="must match guardian.github.local-git-root of the running backend")
    parser.add_argument("--base-file", default=str(ROOT / "samples/openapi/payments-v1.yaml"))
    parser.add_argument("--head-file", default=str(ROOT / "samples/openapi/payments-v2.yaml"))
    parser.add_argument("--pr", type=int, default=7)
    args = parser.parse_args()

    repo_dir, base, head = build_repository(pathlib.Path(args.git_root), pathlib.Path(args.base_file),
                                            pathlib.Path(args.head_file))
    print(f"git repository  {repo_dir}\n  base {base[:7]} (main)  head {head[:7]} (feature/payments-v2)")

    status, repo_or_problem = call(args.api, "POST", "/api/v1/repositories", {
        "provider": "github", "owner": OWNER, "name": NAME, "defaultBranch": "main",
        "externalRepositoryId": str(REPOSITORY_ID), "installationId": str(INSTALLATION_ID)}, ok=(201, 409))
    repo = repo_or_problem
    if status == 409:
        repos = call(args.api, "GET", "/api/v1/repositories?size=200")[1]["items"]
        repo = next((r for r in repos if r["fullName"] == f"{OWNER}/{NAME}"), None)
        if repo is None:
            sys.exit(f"GitHub repository {REPOSITORY_ID} is already connected to another organization "
                     f"({repo_or_problem.get('code', 'CONFLICT')}); use a fresh database or another --api.")
    status, _ = call(args.api, "POST", f"/api/v1/repositories/{repo['id']}/specifications",
                     {"specPath": SPEC_PATH}, ok=(201, 409))
    print(f"registered      {OWNER}/{NAME} -> {SPEC_PATH}")

    payload = {
        "action": "opened",
        "number": args.pr,
        "installation": {"id": INSTALLATION_ID},
        "repository": {"id": REPOSITORY_ID, "full_name": f"{OWNER}/{NAME}", "name": NAME},
        "pull_request": {"number": args.pr, "base": {"ref": "main", "sha": base},
                         "head": {"ref": "feature/payments-v2", "sha": head}},
    }
    body = json.dumps(payload).encode()
    signature = "sha256=" + hmac.new(args.secret.encode(), body, hashlib.sha256).hexdigest()
    started = time.perf_counter()
    _, ack = call(args.api, "POST", "/api/v1/webhooks/github", raw=body, headers={
        "X-GitHub-Event": "pull_request", "X-GitHub-Delivery": str(uuid.uuid4()), "X-Hub-Signature-256": signature})
    print(f"webhook         {ack.get('result')} in {(time.perf_counter() - started) * 1000:.0f} ms")

    deadline = time.time() + 60
    while time.time() < deadline:
        checks = call(args.api, "GET", "/api/v1/integrations/github/checks?size=50")[1]["items"]
        check = next((c for c in checks if c["headSha"] == head), None)
        if check and check["publication"] == "PUBLISHED" and check.get("conclusion"):
            break
        if check and check["publication"] == "DEAD_LETTERED":
            sys.exit(f"check publication failed: {check['errorCode']} {check['errorMessage']}")
        time.sleep(1)
    else:
        deliveries = call(args.api, "GET", "/api/v1/integrations/github/deliveries?size=5")[1]["items"]
        sys.exit("timed out waiting for the PR check; latest deliveries:\n" + json.dumps(deliveries, indent=2))

    print(f"\nPR check        {check['conclusion'].upper()}  -  {check['title']}")
    print(check["summary"])
    if check.get("analysisId"):
        print(f"Dashboard: http://localhost:5173/analyses/{check['analysisId']}")


if __name__ == "__main__":
    main()
