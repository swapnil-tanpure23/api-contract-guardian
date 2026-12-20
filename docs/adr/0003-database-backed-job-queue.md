# ADR 0003: Database-backed analysis queue until the broker phase

- Status: accepted (to be superseded in Phase 3)
- Date: 2026-12-20

## Context
Analysis must be asynchronous, durable, idempotent and retryable (spec §5.3, §15). A message
broker plus transactional outbox is the target, but the first slice has no webhooks and a
broker would add operational weight before it is justified (spec §7.2).

## Decision
The `analysis` row *is* the job. `AnalysisJobQueue` claims work with
`UPDATE … WHERE id = (SELECT … FOR UPDATE SKIP LOCKED)` and sets a lease. The worker:
- marks permanent failures (invalid spec, missing/tampered artifact) `FAILED` immediately;
- retries other failures with exponential backoff + jitter up to `max-attempts`, then marks
  `FAILED` with `ANALYSIS_RETRIES_EXHAUSTED` (the dead-letter equivalent);
- reclaims jobs whose lease expired (crashed worker);
- replaces findings atomically, so at-least-once execution is safe.

## Consequences
- No extra infrastructure; exactly the same durability as the system of record.
- Polling adds light DB load (one indexed query per second per worker when idle).
- Phase 3 introduces an outbox + broker for webhook-driven events; this queue can remain the
  execution mechanism or be replaced by broker consumers.
