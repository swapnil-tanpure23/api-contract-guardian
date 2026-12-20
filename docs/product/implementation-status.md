# Implementation status

Honest map of the specification to this repository. "Done" means code, tests and docs exist.

## Milestone report (spec §30.4)

**Milestone:** Phase 0 foundation + §31 first vertical slice + Phase 2 deterministic engine.

**Implemented**
- Spring Boot backend: organization / repository / specification / analysis modules with
  api → application → domain → infrastructure layering; DTOs at the boundary.
- PostgreSQL schema via Flyway (`V1__core_schema.sql`): uniqueness constraints for repository
  identity, snapshot content hash, analysis identity, idempotency key, finding fingerprint.
- OpenAPI 3.0/3.1 loader + validator (swagger-parser adapter) with local-only `$ref` resolution,
  cycle detection, size/depth/node limits, canonical model.
- Semantic diff engine and 58-rule compatibility catalog (operations, parameters, request bodies,
  responses, schemas, enums, nullability, additionalProperties, read/write-only, composition,
  security). Policy overrides per rule ID.
- Immutable, content-addressed snapshots (filesystem adapter behind `ArtifactStore` port).
- Asynchronous analysis: durable DB-backed queue with `FOR UPDATE SKIP LOCKED`, leases,
  bounded retries with jittered exponential backoff, permanent-failure classification,
  artifact integrity check, manual reprocess.
- REST API with RFC 9457 problem details, correlation IDs, pagination, `Idempotency-Key`,
  `202 Accepted` + `Location`, tenant scoping in every query.
- AI service: strict schemas, redaction, injection-delimited prompt, invented-ID filtering,
  citations from evidence, deterministic fallback, bounded OpenAI adapter.
- React dashboard: analyses list, analysis detail grouped by compatibility, failed/partial
  states never shown as success, loading/empty/error states, keyboard accessible, responsive.
- CI workflow (build, lint, tests, secret scan), docs, ADRs, demo script.

**Tests added:** backend 55 (8 parser, 34 rule-matrix, 5 fixture, 8 HTTP + PostgreSQL integration);
AI service 14; web 2.

**Known limitations / not yet built**

| Spec area | Status |
|---|---|
| Real authentication / authorization | Not built. Dev-only header stub ([ADR 0004](../adr/0004-tenant-resolution-dev-stub.md)). Do not deploy. |
| GitHub App, webhooks, PR checks/comments (Phase 3, §4.1) | Not built. |
| Message broker + transactional outbox (§15) | Replaced for now by a DB-backed queue ([ADR 0003](../adr/0003-database-backed-job-queue.md)). |
| Consumer dependency registry / impact graph (Phase 4) | Not built. |
| Backend → AI service integration, RAG, pgvector (Phase 5) | AI service exists standalone; not called by backend. `aiStatus` is always `NOT_REQUESTED`. |
| LangGraph agents, MCP servers (Phase 6) | Not built. |
| Test generation / isolated runner (Phase 7) | Not built. `testStatus` is always `NOT_RUN`. |
| Policy management API/UI, versioned policies table (§4.7) | Only rule-level overrides in the domain; policy version recorded as `builtin-default`. |
| Constraint changes (min/max, length, pattern, array items count) | Not diffed yet. |
| Remote `$ref` via allowlist | Rejected outright (safe default). |
| OpenTelemetry tracing, dashboards, alerts | Not built. Prometheus endpoint and JSON logs only. |
| S3 artifact adapter | Not built; filesystem adapter only. |
| Container images | Dockerfiles provided but not built/verified in this environment (no Docker available). |

**Security considerations:** remote refs rejected (SSRF), size/depth/node limits (DoS),
artifact hash verified before analysis (tampering), no stack traces in responses, tenant ID
required on every repository query, AI layer cannot reclassify findings.

**Performance considerations:** parsing and diffing are in-memory and linear in schema size
(expanded `$ref`s are bounded by `max-schema-nodes`); webhook/API paths never run analysis
inline; findings are paginated. Not yet load-tested (spec §27 scenarios outstanding).

**Next milestone:** Phase 3 — GitHub App integration, webhook verification + persistence,
outbox, broker, PR check publication.
