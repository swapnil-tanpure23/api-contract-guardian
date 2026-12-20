# Threat model (initial — first slice)

Scope: backend API, analysis worker, artifact store, AI service, dashboard. GitHub integration,
MCP tools and test execution are not built; their threats (spec §19) remain open and must be
addressed before those features ship.

| Threat | Status | Mitigation in place | Remaining work |
|---|---|---|---|
| Unauthenticated access | **Open for non-local use** | Tenant header trusted only in `local` profile; otherwise 401 | Real auth (OIDC / GitHub App identity) before any shared deployment |
| Cross-tenant data exposure | Mitigated | `TenantId` required by controllers; every query filters by `organization_id`; other tenants' IDs return 404; integration test `tenantsCannotSeeEachOthersData` | Add tenant checks to new modules; consider DB row-level security |
| SSRF / file read via `$ref` | Mitigated | Parser runs with resolution disabled; only `#/components/...` refs followed; others rejected | Allowlisted remote resolver if ever needed |
| Resource exhaustion via spec | Mitigated | Max document size, schema depth and total node budget; YAML parsed by swagger-parser (SnakeYAML alias limits) | Request body size limit at the ingress; per-tenant quotas |
| Artifact tampering | Mitigated | Content-addressed storage; SHA-256 verified before analysis; mismatch → `FAILED` | Object-lock / versioning in S3 |
| Path traversal in artifact store | Mitigated | Paths derived only from validated hex hashes | — |
| Duplicate processing | Mitigated | Unique constraints, idempotency keys, SKIP LOCKED claims, atomic finding replacement | Webhook delivery IDs (Phase 3) |
| Information leakage in errors | Mitigated | Problem details without stack traces; correlation ID for support | — |
| Secret leakage to LLM | Mitigated (AI service) | Regex redaction of tokens, keys, JWTs, emails before any provider call | Entropy-based detection; redaction audit log |
| Prompt injection via spec text | Mitigated (AI service) | Findings serialized as JSON inside `<untrusted_findings>`; system prompt forbids following embedded instructions; output schema has no classification field; unknown fingerprints dropped; citations built from evidence, not model output | Evaluation dataset with injection cases (spec §18.5) |
| Model hallucination / reclassification | Mitigated | Deterministic engine is source of truth; AI status `FALLBACK` vs `COMPLETED` is explicit | — |
| Excessive LLM cost | Partially | Bounded retries, timeouts, max findings per request | Token budgets, caching by evidence hash, quotas |
| Dependency compromise | Partially | Pinned versions, Maven wrapper checksum, npm lockfile, pip lock | Dependency + container scanning in CI |
| Secrets in repo | Mitigated | `.env` ignored; `.env.example` placeholders only; gitleaks in CI | — |
