# Analysis workflow

```text
Client                      Backend API                     PostgreSQL            Worker
  │ POST /snapshots (base)     │ parse+validate, sha256         │                     │
  │───────────────────────────▶│ put artifact, insert snapshot ▶│                     │
  │ POST /snapshots (head)     │ (same)                         │                     │
  │ POST /analyses             │ tenant check, idempotency      │                     │
  │───────────────────────────▶│ insert analysis QUEUED ───────▶│                     │
  │◀── 202 + Location ─────────│                                │                     │
  │                            │                                │◀── claim (SKIP LOCKED, lease)
  │                            │                                │    load artifacts, verify hash
  │                            │                                │    parse → normalize → diff
  │                            │                                │    classify (RuleCatalog)
  │                            │                                │◀── replace findings + COMPLETED
  │ GET /analyses/{id}         │                                │                     │
  │───────────────────────────▶│ status + summary ◀─────────────│                     │
```

## Stages inside `ContractAnalyzer`

1. `ContractParser.parse` (adapter: `SwaggerContractParser`)
   - size limit → swagger-parser with `resolve=false` (no I/O) → version check (3.0.x / 3.1.x)
   - local `$ref` resolution for schemas, parameters, request bodies, responses;
     non-local refs rejected (`SPEC_REMOTE_REF_NOT_ALLOWED`); cycles become back-reference nodes
   - canonical model with JSON Pointers for every element
2. `SemanticContractDiffEngine.compare` → ordered `ContractChange` list
3. First matching `CompatibilityRule` → `ContractFinding` (fallback: UNKNOWN)
4. Summary counts per compatibility

## Analysis states

```text
QUEUED ──claim──▶ RUNNING ──success──▶ COMPLETED
   ▲                 │ transient error, attempts < max
   └──scheduleRetry──┤
                     │ permanent error / retries exhausted
                     ▼
                  FAILED ──reprocess (manual)──▶ QUEUED
```

`PARTIALLY_COMPLETED` is reserved for when optional stages (AI explanation, tests) are added:
deterministic findings complete, optional stage failed.

## Planned (not built)

GitHub webhook → verify signature → persist delivery (idempotency) → outbox event → fetch
base/head specs at commit SHAs → this pipeline → optional AI explanation → GitHub check.
