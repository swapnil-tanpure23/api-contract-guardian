# API Contract Guardian

Detects API contract changes, classifies their compatibility deterministically, and shows
evidence-backed findings. AI assists with explanations; it never decides what is breaking.

> Built from `API_Contract_Guardian_Specification.md` v1.0. This repository implements
> phases 0 and 2 to 7, and the security part of phase 8. See [docs/product/implementation-status.md](docs/product/implementation-status.md)
> for exactly what exists and what does not.

## What works today

1. Register a repository and an OpenAPI file location (tenant-scoped REST API).
2. Upload OpenAPI 3.0 / 3.1 documents (YAML or JSON) as immutable, content-addressed snapshots.
   Invalid, oversized or unsafe documents (remote `$ref`, dangling refs) are rejected with
   structured RFC 9457 errors.
3. Request an analysis of base → head. It is queued durably (`202 Accepted`), processed
   asynchronously by a worker, idempotent, retried with backoff, and never reported as
   "no issues" when it fails.
4. A deterministic semantic diff + 80-rule compatibility catalog produces findings with rule ID,
   compatibility, severity, exact JSON Pointers, before/after values, client impact, assumptions
   and remediation. Organization policy can override a rule's classification.
5. **GitHub pull requests**: a signed webhook triggers analysis of every registered spec at the
   PR's base and head commits, and a check run (`failure` / `neutral` / `success`) is published
   on the PR, created once and then updated. Duplicates are ignored; failures retry and are
   dead-lettered visibly. See [docs/integrations/github-app.md](docs/integrations/github-app.md).
   Try it locally without GitHub: `python scripts/simulate_pr_webhook.py`.
6. **Sign in with GitHub**, organizations with viewer / member / admin roles, CSRF-protected
   server-side sessions in PostgreSQL, proof of access before a GitHub installation is bound,
   and an append-only **audit log** of sensitive actions.
7. Findings carry base/head **line numbers**, and findings from one edit are grouped as one change.
8. React dashboard: sign-in, organization switcher, members and audit pages, analyses with PR
   check and findings grouped by compatibility.
9. Python AI service returns grounded explanations for findings: strict output validation,
   redaction, prompt-injection delimiting, and a deterministic fallback when the LLM is
   disabled or misbehaves. The backend calls it after each analysis when `AI_ENABLED=true`.
10. **Agent review** (LangGraph, optional): explains findings, plans tests and drafts a pull request
    comment. Agents use only allowlisted MCP tools, every call is recorded, and nothing is posted
    until an admin approves the exact text. Runs survive restarts.
11. **Contract tests**: generates the requests an existing client would send, runs them against a
    deployment through an isolated runner, and links failures to the findings that predict them.
    Results come only from the runner. Suites export to Postman.

## Architecture

```text
apps/web (React/TS) ──/api──▶ apps/backend (Spring Boot modular monolith) ──▶ PostgreSQL
                                 │  repository · specification · analysis modules
                                 │  AnalysisWorker ◀─ durable job queue (analysis table, SKIP LOCKED)
                                 └─ artifact store (content-addressed; filesystem adapter in dev)
                                 │  explanation and workflow workers
                                 ▼
apps/ai-service (FastAPI, LangGraph) ── LLM provider port (none | openai)
        │ MCP, with the run's capability
        ▼
mcp-servers/contract-server ──▶ backend tool gateway (/internal/v1: allowlist, scope, approval, audit)

apps/test-runner (locked-down container) ── pulls runs from the backend ──▶ sends tests to the allowed target
```

Details: [system overview](docs/architecture/system-overview.md) ·
[analysis workflow](docs/architecture/analysis-workflow.md) ·
[compatibility rules](docs/architecture/compatibility-rules.md) ·
[MCP security](docs/architecture/mcp-security.md) · [ADRs](docs/adr/) · [threat model](docs/security/threat-model.md)

## Prerequisites

| Tool | Version | Notes |
|---|---|---|
| JDK | 21 | Maven is provided by `./mvnw` |
| Node.js | 22 LTS recommended (≥ 20.19) | ESLint 10 needs ≥ 20.19 |
| Python | 3.12 | |
| Docker | optional | Only needed for `docker compose`; the backend can run without it |

## Quick start (no Docker needed)

```powershell
# 1. Backend on :8080 with embedded PostgreSQL (real Postgres binaries, data in apps/backend/.data)
cd apps/backend
./mvnw spring-boot:test-run

# 2. In a second terminal: seed a demo analysis (payments v1 -> v2, 7 breaking changes)
python scripts/demo_analysis.py
#    ...or simulate a GitHub pull request end to end (git repo + signed webhook + PR check)
python scripts/simulate_pr_webhook.py

# 3. Dashboard on :5173 (proxies /api to :8080)
cd apps/web
copy .env.example .env.local
npm install
npm run dev
```

Open the "Dashboard:" link the demo script prints.

If a previous backend was killed rather than stopped with Ctrl+C, its embedded PostgreSQL can
keep port 54329 busy. Stop that `postgres` process, or run a second instance with
`GUARDIAN_DEV_PG_PORT`, `GUARDIAN_DEV_PG_DATA` and `APP_PORT` set. The dashboard honours
`WEB_PORT` and `API_PROXY_TARGET`.

### With Docker / your own PostgreSQL

```powershell
docker compose -f infrastructure/compose/docker-compose.yml up -d
cd apps/backend
$env:SPRING_PROFILES_ACTIVE = "local"; $env:DATABASE_PASSWORD = "change_me"; ./mvnw spring-boot:run
```

Flyway migrates the schema on startup; the `local` profile also seeds the dev organization
`00000000-0000-0000-0000-000000000001`.

### AI service

```powershell
cd apps/ai-service
python -m venv .venv
.venv\Scripts\pip install -r requirements.lock
.venv\Scripts\uvicorn app.main:app --port 8000
```

`AI_PROVIDER=none` (default) returns deterministic template explanations. To use a model set
`AI_PROVIDER=openai`, `AI_API_KEY`, `AI_MODEL` (see `.env.example`).

### Agent review

Needs the AI service above and the MCP server. Set the same `BACKEND_INTERNAL_TOKEN` (any long
random value) in all three terminals, and `AGENTS_ENABLED=true` for the backend.

```powershell
cd mcp-servers/contract-server
python -m venv .venv
.venv\Scripts\pip install -r requirements.lock
.venv\Scripts\python -m contract_server        # http://localhost:8100/mcp
```

Then run `python scripts/simulate_pr_webhook.py`, open the analysis, start an agent review with
"Draft a pull request comment" ticked, and decide on the **Approvals** page. Locally the comment
is only logged by the `LOCAL_GIT` client.

### Contract tests

Generating and exporting tests needs no setup: open a completed analysis and choose "Generate
tests". To run them locally, start the backend with `TEST_RUNS_ENABLED=true`,
`TEST_RUNNER_TOKEN=<any random value>` and, because there is no container here,
`TEST_REQUIRE_ISOLATION=false`. Then, in two more terminals:

```powershell
python scripts/demo_payments_service.py      # a service with the breaking v2 behaviour, port 9100
```

```powershell
cd apps/test-runner
python -m venv .venv
.venv\Scripts\pip install -r requirements.lock
$env:TEST_RUNNER_TOKEN = "<the same value>"
$env:RUNNER_ALLOWED_HOSTS = "127.0.0.1:9100"
$env:RUNNER_ALLOW_PRIVATE_ADDRESSES = "true"
$env:RUNNER_ALLOW_UNISOLATED = "true"
.venv\Scripts\python -m test_runner
```

On the analysis page add the target `http://127.0.0.1:9100` with `pay_1` as the payment ID, and
run the tests. Outside local development use the container
(`infrastructure/compose/test-runner.yml`); see the [runbook](docs/runbooks/contract-tests.md).

## Tests

```powershell
cd apps/backend; ./mvnw verify            # 181 tests: parser, rule matrix, fixtures, HTTP+PostgreSQL integration
cd apps/ai-service; .venv\Scripts\ruff check .; .venv\Scripts\python -m pytest
cd apps/test-runner; .venv\Scripts\ruff check .; .venv\Scripts\python -m pytest
cd mcp-servers/contract-server; .venv\Scripts\ruff check .; .venv\Scripts\python -m pytest
cd apps/web; npm run lint; npm run typecheck; npm test; npm run build
```

Backend integration tests use Testcontainers when Docker is available and embedded PostgreSQL
otherwise — always a real PostgreSQL, never an in-memory substitute.

## API at a glance

Users sign in with GitHub; sessions are server-side ([ADR 0007](docs/adr/0007-authentication-and-authorization.md)).
Every `/api/v1` request acts for one organization, named by `X-Organization-Id` (optional when
the user belongs to exactly one) and checked against the user's membership and role:
`GET` needs **viewer**, changes need **member**, managing repositories, members and the audit log
needs **admin**. Changes made with a session must echo the `XSRF-TOKEN` cookie as `X-XSRF-TOKEN`.
**Local dev only:** without sign-in, the `local` profile trusts `X-Organization-Id` as before;
startup refuses that mode under any other profile.

| Method | Path | |
|---|---|---|
| GET | `/api/v1/auth/session` | who is signed in, their organizations, sign-in URL (public) |
| GET | `/oauth2/authorization/github` | start "Sign in with GitHub" (browser) |
| POST | `/api/v1/auth/logout` | sign out |
| POST | `/api/v1/organizations` | create an organization (caller becomes admin) |
| GET/POST | `/api/v1/members` | list / add by GitHub login (user must have signed in once) |
| PATCH/DELETE | `/api/v1/members/{userId}` | change role / remove (an organization keeps ≥ 1 admin) |
| GET | `/api/v1/audit-events` | append-only audit log (admin) |
| POST/GET | `/api/v1/repositories` | register / list |
| GET/PATCH/DELETE | `/api/v1/repositories/{id}` | read / update branch / disconnect |
| POST/GET | `/api/v1/repositories/{id}/specifications` | register spec path / list |
| POST | `/api/v1/specifications/{id}/snapshots` | upload document (`{content, commitSha?, label?}`) |
| POST | `/api/v1/specifications/{id}/validate` | validate without storing |
| POST | `/api/v1/analyses` | request analysis → `202` (+ optional `Idempotency-Key`) |
| GET | `/api/v1/analyses[/{id}]` | list / status + summary |
| GET | `/api/v1/analyses/{id}/findings?compatibility=BREAKING` | paged findings |
| POST | `/api/v1/analyses/{id}/reprocess` | re-queue a FAILED analysis |
| GET | `/api/v1/analyses/{id}/impact` | affected consumers with evidence; unknown impact marked unknown ([ADR 0008](docs/adr/0008-consumer-impact-analysis.md)) |
| POST/GET | `/api/v1/consumers` | register / list consumers |
| GET/PATCH/DELETE | `/api/v1/consumers/{id}` | read / update / delete (with its dependencies) |
| GET/POST | `/api/v1/consumers/{id}/dependencies` | list / register a confirmed dependency (`scope` API, OPERATION or SCHEMA, `evidenceReference` required) |
| DELETE | `/api/v1/consumers/{id}/dependencies/{dependencyId}` | remove |
| POST/GET | `/api/v1/consumers/{id}/spec-imports` | import the consumer's copy of an API as inferred dependencies / list imports |
| GET | `/api/v1/specifications/{id}/dependents` | every consumer dependency on one API |
| GET/POST | `/api/v1/analyses/{id}/explanations` | grounded AI explanations with citations and evidence status / re-run the AI stage ([ADR 0009](docs/adr/0009-rag-and-grounded-explanations.md)) |
| GET | `/api/v1/analyses/{id}/knowledge/search?q=` | inspect retrieval for an analysis (structural, keyword and vector ranks) |
| GET/POST | `/api/v1/knowledge/documents` | list / add a Markdown policy, migration guide or architecture note (adding: ADMIN) |
| GET/DELETE | `/api/v1/knowledge/documents/{id}` | read / delete (ADMIN) |
| POST | `/api/v1/knowledge/reindex` | drop and rebuild the organization's knowledge index (ADMIN) |
| POST/GET | `/api/v1/analyses/{id}/workflows` | start an agent review (`{workflowType, publishComment}`) / list runs ([ADR 0010](docs/adr/0010-agent-workflows-and-mcp.md)) |
| GET | `/api/v1/workflows/{id}` | status, summary and test plan |
| GET | `/api/v1/workflows/{id}/tool-calls` | every tool call of the run, refused ones included |
| POST | `/api/v1/workflows/{id}/cancel` | stop a run and expire its pending approval |
| GET | `/api/v1/approvals[/{id}]?status=PENDING` | what agents asked to post, with the exact text |
| POST | `/api/v1/approvals/{id}/approve`, `/reject` | decide (ADMIN); `payloadSha256` must match the text reviewed |
| POST/GET | `/api/v1/analyses/{id}/test-plans` | generate contract tests / list suites ([ADR 0011](docs/adr/0011-contract-tests-and-isolated-runner.md)) |
| GET | `/api/v1/test-plans/{id}/postman` | export as a Postman collection |
| POST/GET | `/api/v1/repositories/{id}/test-targets` | register (ADMIN) / list where tests may be sent |
| DELETE | `/api/v1/test-targets/{id}` | delete a target (ADMIN) |
| POST | `/api/v1/test-runs` | run a reviewed suite (`{testPlanId, targetId, contentSha256}`) → `202` |
| GET | `/api/v1/analyses/{id}/test-runs`, `/api/v1/test-runs/{id}[/report]` | runs / results and failure groups / stored report |
| POST | `/api/v1/test-runs/{id}/cancel` | stop a run |

## Repository layout

```text
apps/backend        Spring Boot 3.5 / Java 21 modular monolith (api-server + analysis worker)
apps/ai-service     FastAPI service: grounded explanations, LangGraph workflows, provider abstraction
apps/test-runner    isolated runner for generated contract tests
apps/web            React 19 + TypeScript dashboard
mcp-servers/        contract MCP server (facade over the backend's tool gateway)
samples/            OpenAPI fixtures + expected findings (shared by backend tests)
docs/               architecture, ADRs, security, runbooks, API guidelines
infrastructure/     docker compose for local dependencies
scripts/            demo and developer scripts
```
