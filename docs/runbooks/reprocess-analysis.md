# Runbook: reprocess a failed analysis

## When
An analysis is `FAILED` and the cause has been fixed (e.g. artifact restored, worker bug fixed
and deployed, rule-set version mismatch resolved by deploying the right version).

## Steps
1. Inspect the failure:
   `GET /api/v1/analyses/{id}` → `errorCode`, `errorMessage`, `attempts`.
   Logs: search JSON logs for `analysisId=<id>`.
2. Decide:
   - `SPEC_*` codes: the stored document is invalid; reprocessing will fail again. Upload a fixed
     snapshot and request a new analysis instead.
   - `ARTIFACT_MISSING` / `ARTIFACT_INTEGRITY`: restore the artifact from backup (path is derived
     from the snapshot's `contentHash`) before reprocessing.
   - `ANALYSIS_RETRIES_EXHAUSTED`: check logs for the underlying exception; fix, deploy, then reprocess.
3. Re-queue: `POST /api/v1/analyses/{id}/reprocess` → `202`, status `QUEUED`, attempts reset.
4. Verify: `GET /api/v1/analyses/{id}` reaches `COMPLETED`.

Reprocessing is idempotent: findings are replaced atomically.
