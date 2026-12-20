# ADR 0004: Development-only tenant resolution

- Status: accepted (temporary)
- Date: 2026-12-20

## Context
Every query must be tenant-scoped in the backend (spec §5.4, §30.5). Real authentication
(OIDC users, GitHub App installation identity) is not part of the first slice.

## Decision
Controllers receive a `TenantId` argument resolved by `TenantResolver`; services take it
explicitly and every repository query includes `organization_id`. Resolution currently trusts
the `X-Organization-Id` header **only when** `guardian.security.dev-tenant-header-enabled=true`,
which is set solely by the `local` profile and tests. Otherwise every tenant-scoped request is
rejected with 401.

## Consequences
- The enforcement path (scoped queries, 404 for other tenants' resources) is real and tested;
  only *identity* is stubbed.
- **The application must not be exposed beyond localhost** until an authentication ADR is
  implemented. Replacing the resolver does not require changing services or queries.
