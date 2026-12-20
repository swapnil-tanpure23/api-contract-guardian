# API guidelines

- Versioned paths: `/api/v1/...`. Breaking changes require `/api/v2`.
- JSON, camelCase fields, ISO-8601 UTC timestamps, UUID identifiers.
- Errors: RFC 9457 `application/problem+json` with `code` (stable, machine-readable) and
  `correlationId`. Validation errors add `errors[]`. Never stack traces.
- Status codes: `201` + `Location` for created resources; `202` + `Location` for async work;
  `404` for missing *or other tenants'* resources; `409` state/idempotency conflicts;
  `422` semantically invalid input (e.g. invalid OpenAPI); `401` unauthenticated.
- Collections are paginated: `?page=0&size=50` (max 200) →
  `{items, page, size, totalItems, totalPages}`. Filters are allowlisted query parameters.
- Long-running, client-triggered operations accept `Idempotency-Key` (≤128 chars). Replaying a
  key with a different body returns `409 IDEMPOTENCY_KEY_REUSED`.
- Every response carries `X-Correlation-Id` (accepted from the client if well-formed).
- DTOs only; JPA entities are never serialized.
