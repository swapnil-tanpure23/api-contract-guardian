# ADR 0001: Modular monolith for the Java core, separate Python AI service

- Status: accepted
- Date: 2026-12-20

## Context
Spec §6.1 recommends a modular monolith with separately deployed AI service and workers.
The first slice has one team, one database and no measured scaling need.

## Decision
One Spring Boot application (`apps/backend`) containing modules `repository`, `specification`,
`analysis` (and later `integration`, `policy`, `dependency`), each layered
`api → application → domain → infrastructure`. The analysis worker runs in the same process,
toggled by `guardian.analysis.worker.enabled`, so it can be deployed as a separate process from
the same artifact when load requires. The AI service is a separate FastAPI app.

Domain packages (`*.domain`) do not import Spring, JPA, swagger-parser or HTTP classes.

## Consequences
- Simple local development and deployment; module boundaries are package-level and must be
  kept by review (consider ArchUnit tests when the codebase grows).
- Splitting `analysis-worker` / `integration-worker` later needs only a deployment change.
- Spring Boot 3.5.x was chosen because the spec mandates 3.x. Spring Boot 4.x is current;
  plan the migration once 3.5 OSS support ends for this project's timeline.
