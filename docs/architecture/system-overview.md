# System overview

## Deployable units (current)

| Unit | Tech | Responsibility |
|---|---|---|
| `apps/backend` | Java 21, Spring Boot 3.5 | REST API, tenant scoping, specification ingestion, analysis queue + worker |
| `apps/ai-service` | Python 3.12, FastAPI | Grounded explanations of deterministic findings (standalone for now) |
| `apps/web` | React 19, TypeScript, TanStack Query | Dashboard |
| PostgreSQL 16 | | System of record and job queue |
| Artifact store | filesystem (dev) → S3 (later) | Immutable specification documents by SHA-256 |

## Backend modules

```text
com.example.apiguardian
├── shared          error handling (RFC 9457), correlation IDs, tenant resolution, paging
├── organization    tenant entity
├── repository      code repositories (GitHub)
├── specification   spec locations, snapshots, ContractParser port + swagger-parser adapter,
│                   ArtifactStore port + filesystem adapter, canonical model (domain)
└── analysis        domain: diff engine, rules, analyzer facade (pure Java)
                    application: AnalysisService, AnalysisProcessor, AnalysisWorker
                    infrastructure: JPA entities, job queue, configuration
```

Dependency rule: `api → application → domain`; `infrastructure` implements ports. The
`analysis.domain` and `specification.domain` packages have no framework imports.

## Data model

See `apps/backend/src/main/resources/db/migration/V1__core_schema.sql`.

```text
organization 1─* code_repository 1─* api_specification 1─* specification_snapshot
                                          │                    ▲ base / head
                                          └──────1─* analysis ─┘
                                                     1─* contract_finding
```

Key constraints: `uq_snapshot_content (specification_id, content_hash)` makes uploads
idempotent; `uq_analysis_identity` makes equivalent analysis requests return the same analysis;
`uq_finding_identity (analysis_id, fingerprint)` prevents duplicate findings.

Deviation from spec §8.1: `ApiSpecification` is split into a stable *location*
(`api_specification`) and immutable *versions* (`specification_snapshot`). This lets analyses
reference exact immutable inputs, which reproducibility requires.

## Failure semantics

| Situation | Result |
|---|---|
| Invalid / unsafe spec at upload | `422` with structured `errors[]`; nothing stored |
| Spec invalid at analysis time, artifact missing, hash mismatch | analysis `FAILED` with `errorCode`; no summary |
| Unexpected error | retried with backoff, then `FAILED` / `ANALYSIS_RETRIES_EXHAUSTED` |
| Worker crash mid-job | lease expires, job reclaimed |
| AI provider down (AI service) | `status: FALLBACK`, deterministic explanations; findings unaffected |

A failed analysis never exposes a `summary`, so no client can render it as "0 breaking changes".
