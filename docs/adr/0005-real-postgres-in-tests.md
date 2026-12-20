# ADR 0005: Always test against real PostgreSQL

- Status: accepted
- Date: 2026-12-20

## Context
Migrations, JSONB mapping and `SKIP LOCKED` semantics must be verified for real. Not every
developer machine has Docker.

## Decision
`PostgresTestDatabase` uses Testcontainers when Docker is available (CI) and Zonky embedded
PostgreSQL binaries otherwise. No H2 or other substitute. The same embedded binaries power
`./mvnw spring-boot:test-run` for Docker-less local development (`LocalDevApplication`,
test scope only — never on the production classpath).

## Consequences
- First run downloads PostgreSQL binaries from Maven Central (~10 MB).
- Test behavior matches production database semantics.
