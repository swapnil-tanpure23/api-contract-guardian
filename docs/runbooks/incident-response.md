# Runbook: incident response (initial)

1. **Detect** — `/actuator/health` (liveness/readiness), Prometheus metrics at
   `/actuator/prometheus`, error-rate and analysis failure rate.
2. **Triage** — gather correlation IDs from client reports (`X-Correlation-Id` header and
   `correlationId` in problem responses); search structured logs by `correlationId` / `analysisId`.
3. **Stuck queue** — `SELECT status, count(*) FROM analysis GROUP BY status;`
   `RUNNING` rows with expired `lease_expires_at` are reclaimed automatically; if none progress,
   check worker logs and `guardian.analysis.worker.enabled`.
4. **Mitigate** — scale out backend instances (workers claim with SKIP LOCKED); disable the
   worker on API-only instances via `GUARDIAN_ANALYSIS_WORKER_ENABLED=false`.
5. **Recover** — reprocess failed analyses ([reprocess-analysis.md](reprocess-analysis.md)).
6. **Review** — blameless postmortem; add a test reproducing the failure.
