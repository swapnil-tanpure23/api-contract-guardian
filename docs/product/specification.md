# API Contract Guardian
## Product Requirements, Architecture, Engineering Standards, and Implementation Blueprint

**Document type:** Technical Product & Engineering Specification  
**Project:** API Contract Guardian  
**Version:** 1.0  
**Status:** Baseline specification for implementation  
**Primary goal:** Build a production-minded platform that detects API contract changes, evaluates compatibility and downstream impact, generates and executes contract tests, and assists developers through controlled AI workflows.

---

## 1. Executive Summary

API Contract Guardian is an AI-assisted API governance and change-intelligence platform. It continuously observes API specifications and implementation changes, compares contract versions, identifies breaking and potentially risky changes, maps affected consumers, generates targeted tests, and produces actionable review reports.

The platform must be useful even when the LLM is unavailable. Deterministic OpenAPI parsing, semantic diffing, compatibility rules, dependency mapping, and test execution are the source of truth. LLMs enhance explanations, impact reasoning, test suggestions, and developer experience; they must not replace deterministic validation.

### Core promise

When a developer changes an API, the platform should answer:

1. What changed?
2. Is the change backward-compatible?
3. Which consumers or endpoints may be affected?
4. What evidence supports the finding?
5. Which tests should be added or run?
6. What action should the team take before merging?

### Non-goals for the first release

- Replacing API gateways or service meshes.
- Automatically deploying production changes.
- Automatically merging pull requests.
- Guaranteeing semantic compatibility from source code alone.
- Treating LLM output as authoritative security or compatibility evidence.
- Supporting every API description format on day one. OpenAPI 3.0 and 3.1 are the initial supported formats.

---

## 2. Product Principles

1. **Deterministic first:** Contract parsing, diffing, compatibility classification, and policy evaluation must be deterministic and reproducible.
2. **Evidence over confidence language:** Every finding must point to the exact specification paths, schema elements, or dependency records that support it.
3. **Human control:** Creating branches, posting PR comments, modifying specifications, and other write actions require explicit authorization and configurable approval.
4. **Fail safely:** If analysis is incomplete, report an incomplete result; never report “no breaking changes” when a required stage failed.
5. **Asynchronous by default:** Webhook-triggered analysis must not block GitHub webhook responses or normal API traffic.
6. **Idempotent processing:** Duplicate webhooks and retried jobs must not create duplicate findings or comments.
7. **Tenant isolation:** One organization, project, repository, or user must not access another tenant's data.
8. **Observable and explainable:** Every workflow has a traceable execution record, stage timings, tool-call records, and structured errors.
9. **Performance budgets:** Expensive LLM calls, indexing, and test execution must not sit on latency-sensitive request paths.
10. **Provider independence:** LLM and embedding providers must be replaceable behind interfaces.

---

## 3. Target Users and Main Use Cases

### 3.1 Users

- Backend developers changing APIs.
- API/platform engineers maintaining shared contracts.
- QA engineers creating consumer-driven and regression tests.
- Engineering managers reviewing release risk.
- DevOps engineers integrating contract checks into CI/CD.

### 3.2 Primary use cases

**UC-01: Register a repository**
- User connects a GitHub repository.
- System validates access and repository settings.
- User selects OpenAPI specification locations and default branch.
- System imports the current contract and indexes relevant metadata.

**UC-02: Analyze a pull request**
- GitHub sends a webhook.
- System acknowledges quickly and queues an analysis job.
- System fetches base and head revisions.
- Deterministic engine computes the contract diff.
- Policy engine classifies changes.
- Dependency graph identifies potentially affected consumers.
- AI generates explanations and test recommendations where useful.
- Results appear in the dashboard and optionally as a PR check/comment.

**UC-03: Explore API impact**
- User selects an API operation or schema.
- System shows known consumers, dependency paths, affected versions, and evidence.
- User can inspect the exact contract changes.

**UC-04: Generate contract tests**
- System creates test suggestions from changed operations and schemas.
- Developer reviews the generated test plan.
- Tests run in an isolated environment or are exported to the repository.
- Results are stored with the analysis.

**UC-05: Configure governance policies**
- Team defines rules such as “breaking changes require a major version” or “deprecated fields must remain for 90 days.”
- Policy evaluation is deterministic and versioned.

**UC-06: Ask questions about API contracts**
- User asks questions such as “Which consumers use this response field?”
- RAG retrieves relevant API specifications, dependency metadata, policies, and prior analysis evidence.
- Answer includes source citations and repository revision.

---

## 4. Functional Requirements

### 4.1 Repository and integration management

- Connect GitHub repositories using least-privilege authorization.
- Support GitHub App installation as the preferred production integration.
- Support repository selection, branch selection, and specification path configuration.
- Receive and verify GitHub webhooks.
- Handle webhook redelivery and duplicate events idempotently.
- Support manual analysis by repository, branch, commit SHA, or PR.
- Store integration health, permissions, and last successful synchronization.
- Allow disconnecting a repository and revoking credentials.

### 4.2 OpenAPI ingestion

- Support OpenAPI 3.0.x and 3.1.x.
- Validate documents before analysis.
- Resolve local `$ref` references safely.
- Support remote references only through an explicit allowlist and safe network policy.
- Detect circular references and report them clearly.
- Preserve source file, JSON Pointer, operation ID, schema name, and line/column information where available.
- Normalize documents into a canonical internal representation.
- Store the original artifact and its content hash.
- Support JSON and YAML.
- Reject oversized, malformed, or unsafe documents with structured errors.

### 4.3 Contract diff and compatibility analysis

Compare base and head revisions and identify at least:

**Operations**
- Added or removed paths.
- Added or removed HTTP methods.
- Changed operation IDs.
- Changed tags and security requirements.
- Changed request parameters.
- Changed request body media types.
- Changed response status codes and media types.

**Parameters**
- Added or removed path, query, header, and cookie parameters.
- Required/optional changes.
- Type, format, enum, default, and constraint changes.
- Serialization changes.

**Schemas**
- Added or removed properties.
- Required-property changes.
- Type and format changes.
- Enum additions/removals.
- Minimum/maximum, length, pattern, and array-item changes.
- `nullable`, `readOnly`, and `writeOnly` changes.
- Composition changes involving `allOf`, `oneOf`, and `anyOf`.
- Additional-properties changes.

**Security**
- Added, removed, or changed security schemes.
- Operation-level security changes.
- OAuth scopes and authentication requirement changes.

**Compatibility classification**
- `BREAKING`
- `POTENTIALLY_BREAKING`
- `NON_BREAKING`
- `INFORMATIONAL`
- `UNKNOWN`

The compatibility engine must be configurable by consumer direction and organizational policy. For example, adding an optional response property is generally backward-compatible for tolerant consumers, while adding a required request property is generally breaking for existing clients.

Do not assume all schema changes have a universal compatibility meaning. Record the rule, context, and assumptions used.

### 4.4 Consumer impact analysis

- Maintain a dependency registry connecting consumers to provider APIs, operations, and schema elements.
- Support manual dependency registration initially.
- Support ingestion of consumer OpenAPI specifications and service metadata as a later enhancement.
- Represent provider-consumer relationships as a graph.
- Identify direct and transitive affected consumers where evidence exists.
- Clearly distinguish confirmed dependencies from inferred dependencies.
- Never invent a consumer relationship based only on an LLM guess.
- Show dependency evidence, source, last observed revision, and confidence category.

### 4.5 AI-assisted analysis

Use LLMs for:
- Plain-language explanation of deterministic findings.
- Summarizing PR contract impact.
- Suggesting test scenarios.
- Explaining policy violations.
- Answering questions grounded in retrieved evidence.
- Drafting migration guidance.

LLMs must not:
- Override deterministic compatibility classifications.
- fabricate consumers or API references.
- run arbitrary commands.
- access secrets or unrestricted repositories.
- post comments or modify files without configured authorization.
- claim a test passed unless a test runner returned a successful result.

All AI output must be validated against a strict schema. Invalid output must be retried within a bounded policy or replaced with a safe fallback.

### 4.6 Test generation and execution

- Generate test scenarios from changed operations, schemas, and compatibility findings.
- Include positive, negative, boundary, authentication, and serialization cases where relevant.
- Support exporting test definitions and generated test code.
- Support execution using a pluggable runner.
- First release may support REST Assured or Postman/Newman-style execution; choose one primary runner to keep scope controlled.
- Execute tests in an isolated container with network restrictions and resource limits.
- Capture test name, input, expected result, actual result, duration, logs, and status.
- Never execute generated code in the application server process.
- Separate test generation from test execution and test-result interpretation.

### 4.7 Governance and policy

- Version policies and retain the policy version used for each analysis.
- Provide built-in policies:
  - No removal of an operation without a deprecation period.
  - Required request properties cannot be added in a minor release.
  - Breaking changes require a major version increment.
  - Security requirements cannot be weakened without approval.
  - Deprecated fields must include a sunset date or migration note.
  - Every breaking change must include a migration guide.
- Allow repository-level overrides with organization-level guardrails.
- Provide warn, fail, and require-approval enforcement modes.

### 4.8 Reporting and notifications

- Dashboard showing repositories, analyses, findings, trends, and integration status.
- PR check summary with severity and findings count.
- Optional PR comment with concise findings and links to detailed evidence.
- Export reports as JSON and Markdown.
- Notifications through GitHub initially; Slack or email can be added later.
- Avoid repeated comments by updating a single bot comment where possible.

---

## 5. Non-Functional Requirements and Performance Budgets

These are initial engineering targets, not guarantees. Measure them under a documented workload and revise based on evidence.

### 5.1 Latency and throughput targets

| Area | Initial target |
|---|---:|
| Webhook acknowledgement | p95 under 500 ms |
| Normal API read endpoints | p95 under 300 ms |
| Queue submission | p95 under 200 ms |
| Deterministic diff for a typical spec | under 5 seconds |
| Small-spec end-to-end analysis without LLM | under 10 seconds |
| LLM-assisted analysis | asynchronous; target under 30 seconds for typical jobs |
| Dashboard first meaningful render | under 2 seconds on a normal connection |
| Duplicate webhook processing | no duplicate logical analysis |

Do not make the webhook request wait for LLMs, GitHub file downloads, indexing, or test execution.

### 5.2 Scalability

- Stateless API instances behind a load balancer.
- Horizontally scalable workers.
- Separate queues or priority lanes for webhook analysis, indexing, and test execution.
- Bounded concurrency for GitHub API and LLM calls.
- Per-tenant rate limits and quotas.
- Backpressure when queues grow.
- Batch embedding requests where supported.
- Cache immutable commit/specification artifacts by content hash.
- Avoid unbounded in-memory document or workflow state.

### 5.3 Reliability

- At-least-once message delivery with idempotent consumers.
- Exponential backoff with jitter for transient failures.
- Dead-letter queue for exhausted retries.
- Circuit breakers for external providers.
- Timeouts for every outbound network and model call.
- Persist workflow state before long-running or irreversible steps.
- Graceful degradation when LLM, vector database, or GitHub is unavailable.
- Never convert an analysis failure into a successful “no issues” result.

### 5.4 Security and privacy

- TLS in transit and encryption at rest.
- Secrets stored in a secret manager, never in source code or logs.
- Least-privilege GitHub permissions.
- Tenant-aware authorization on every resource query.
- Webhook signature verification.
- Audit log for all sensitive actions.
- PII and secret redaction before sending content to an LLM.
- Configurable data retention and deletion.
- Prompt-injection defenses for repository content and retrieved documents.
- Treat code, comments, specifications, issue descriptions, and tool output as untrusted data.
- SSRF protection for remote `$ref` resolution and URL ingestion.
- Restrict outbound network access from test containers.
- Use short-lived credentials where possible.
- Define a threat model before enabling write-capable agents.

---

## 6. Recommended Architecture

### 6.1 Architecture style

Use a **modular monolith for the core Java application**, with a separately deployed Python AI service and asynchronous worker processes.

Do not start with many microservices. The initial system needs clear module boundaries, contracts, and independent scaling points—not distributed complexity everywhere.

Recommended deployable units:

1. `api-server`: Spring Boot REST APIs, authentication, repository management, analysis queries, policy management.
2. `analysis-worker`: deterministic OpenAPI parsing, diffing, policy evaluation, impact analysis.
3. `ai-service`: Python FastAPI, RAG, LLM orchestration, structured AI tasks.
4. `integration-worker`: GitHub webhook processing, repository synchronization, PR checks/comments.
5. `test-runner`: isolated execution environment for generated or selected contract tests.
6. `frontend`: React/TypeScript web application.
7. Infrastructure: PostgreSQL, Redis, message broker, object storage, optional vector store.

For an MVP, `analysis-worker` and `integration-worker` can be modules/processes in fewer deployments. Preserve boundaries in code so they can be separated when workload justifies it.

### 6.2 High-level architecture

```text
                         +----------------------+
                         | React / TypeScript   |
                         | Dashboard            |
                         +----------+-----------+
                                    |
                              HTTPS / REST
                                    |
                         +----------v-----------+
                         | Spring Boot API      |
                         | Auth / Projects      |
                         | Policies / Analysis  |
                         +----+------------+----+
                              |            |
                         PostgreSQL      Redis
                              |
                   +----------v-----------+
                   | Message Broker       |
                   | Analysis / Indexing  |
                   | Test Execution      |
                   +--+---------+--------+
                      |         |
             +--------v--+   +--v----------------+
             | Analysis  |   | Integration Worker|
             | Worker    |   | GitHub Webhooks   |
             +-----+-----+   +--------+----------+
                   |                  |
            OpenAPI parser         GitHub App/API
            Diff engine
            Policy engine
            Impact graph
                   |
             +-----v------------------------+
             | Python AI Service            |
             | RAG / LangGraph / LLM        |
             | Explanation / Test Planning  |
             +-----+------------------------+
                   |
             +-----v------------------------+
             | MCP Client / Tool Gateway    |
             | Allowlisted, audited tools   |
             +------------------------------+

             +------------------------------+
             | Isolated Test Runner         |
             | Container / Resource Limits  |
             +------------------------------+
```

### 6.3 Main workflow: PR analysis

```text
GitHub PR event
    |
    v
Verify webhook signature
    |
    v
Persist event + idempotency key
    |
    v
Acknowledge webhook immediately
    |
    v
Publish analysis request
    |
    v
Fetch base/head specification snapshots
    |
    v
Parse and validate OpenAPI
    |
    v
Normalize contracts
    |
    v
Compute deterministic semantic diff
    |
    v
Evaluate compatibility rules
    |
    v
Resolve known consumer dependencies
    |
    v
Persist deterministic findings
    |
    v
Retrieve relevant policies and documentation
    |
    v
Optional AI explanation + test recommendations
    |
    v
Validate AI structured output
    |
    v
Optional isolated test execution
    |
    v
Aggregate analysis result
    |
    v
Update PR check / approved comment
    |
    v
Notify dashboard
```

If the AI stage fails, deterministic findings must remain available and the analysis status must say `PARTIALLY_COMPLETED` or an equivalent explicit state.

---

## 7. Technology Stack

### 7.1 Recommended stack

| Layer | Technology | Reason |
|---|---|---|
| Backend | Java 21 LTS + Spring Boot 3.x | Mature enterprise backend ecosystem |
| API | REST + OpenAPI | Clear integration contract |
| Frontend | React + TypeScript | Rich developer dashboard |
| AI service | Python + FastAPI | Strong AI ecosystem |
| Agent orchestration | LangGraph | Stateful workflows and approval checkpoints |
| LLM | Provider abstraction; OpenAI initially | Structured output and tool calling |
| Embeddings | Provider abstraction | Replaceable embedding models |
| Relational DB | PostgreSQL | Transactional system of record |
| Vector search | pgvector initially | Reduce operational components; Qdrant is an alternative |
| Cache | Redis | Cache, rate limiting, short-lived coordination |
| Messaging | Kafka or RabbitMQ | Durable asynchronous processing |
| Object storage | S3-compatible storage | Immutable specification snapshots and reports |
| MCP | Official MCP SDK for Python | Standardized tool integration |
| Contract parser | OpenAPI parser/validator library | Deterministic document processing |
| Testing | JUnit 5, Mockito, Testcontainers, Pytest | Automated quality |
| API testing | REST Assured | JVM-friendly API contract tests |
| UI testing | Playwright | Browser automation |
| Observability | OpenTelemetry, Prometheus, Grafana | Traces, metrics, dashboards |
| Logs | Structured JSON logs | Searchable operational evidence |
| CI/CD | GitHub Actions | Build, test, security scan and deploy |
| Containers | Docker | Reproducible runtime |
| Deployment | AWS ECS/Fargate initially | Managed container execution |

Use supported, mutually compatible versions pinned through dependency management. Confirm current framework compatibility before selecting exact patch versions.

### 7.2 Avoid unnecessary technology

- Do not add Kubernetes until deployment complexity requires it.
- Do not use Kafka just to claim Kafka experience; use it when durable event streaming, replay, throughput, or independent consumers justify it.
- Do not add a separate vector database if pgvector meets initial requirements.
- Do not add multiple agent frameworks.
- Do not use a graph database until dependency graph scale and query patterns justify it.
- Do not make every internal call an MCP tool. MCP is for controlled model/tool interoperability, not a replacement for ordinary service APIs.

---

## 8. Domain Model and Data Design

Use PostgreSQL as the source of truth.

### 8.1 Core entities

**Organization**
- `id`
- `name`
- `created_at`

**User**
- `id`
- `organization_id`
- `email`
- `display_name`
- `status`
- `created_at`

**Repository**
- `id`
- `organization_id`
- `provider`
- `external_repository_id`
- `owner`
- `name`
- `default_branch`
- `installation_id`
- `status`
- `created_at`
- `updated_at`

**ApiSpecification**
- `id`
- `repository_id`
- `spec_path`
- `format`
- `openapi_version`
- `current_commit_sha`
- `content_hash`
- `storage_uri`
- `last_indexed_at`

**Analysis**
- `id`
- `organization_id`
- `repository_id`
- `pull_request_number`
- `base_commit_sha`
- `head_commit_sha`
- `status`
- `policy_version_id`
- `started_at`
- `completed_at`
- `error_code`

**ContractFinding**
- `id`
- `analysis_id`
- `rule_id`
- `category`
- `severity`
- `compatibility`
- `summary`
- `details`
- `source_pointer`
- `base_value`
- `head_value`
- `evidence_json`
- `created_at`

**Consumer**
- `id`
- `organization_id`
- `name`
- `repository_id`
- `service_identifier`
- `metadata_json`

**ApiDependency**
- `id`
- `provider_repository_id`
- `consumer_id`
- `operation_id`
- `schema_reference`
- `evidence_source`
- `evidence_reference`
- `verification_status`
- `last_observed_at`

**Policy**
- `id`
- `organization_id`
- `name`
- `version`
- `configuration_json`
- `status`
- `created_at`

**WorkflowRun**
- `id`
- `analysis_id`
- `workflow_type`
- `status`
- `state_json`
- `started_at`
- `completed_at`

**ToolExecution**
- `id`
- `workflow_run_id`
- `tool_name`
- `server_name`
- `input_hash`
- `status`
- `duration_ms`
- `approval_status`
- `error_code`
- `created_at`

**TestRun**
- `id`
- `analysis_id`
- `runner`
- `status`
- `total_tests`
- `passed_tests`
- `failed_tests`
- `duration_ms`
- `report_uri`

### 8.2 Data design rules

- Use UUIDs or another consistent opaque identifier strategy.
- Use foreign keys and appropriate unique constraints.
- Add indexes for organization, repository, analysis status, commit SHA, and creation time.
- Enforce tenant scope in repository/service queries, not only in the UI.
- Store large artifacts in object storage; store metadata and references in PostgreSQL.
- Store JSONB only for genuinely variable structured evidence, not as a substitute for relational modeling.
- Use immutable analysis snapshots so results can be reproduced.
- Add retention policies for raw source snapshots, logs, and AI traces.
- Use optimistic locking where concurrent updates are possible.
- Add database migrations with Flyway or Liquibase.

### 8.3 Important uniqueness/idempotency constraints

Examples:
- Unique webhook delivery ID per integration.
- Unique analysis identity for repository + PR + head SHA + analysis configuration version.
- Unique contract finding identity based on analysis + rule + source pointer + normalized change identity.
- Unique repository external ID within the provider/installation scope.

---

## 9. Backend Module Design

Suggested Java package layout:

```text
com.example.apiguardian
├── ApiGuardianApplication.java
├── shared
│   ├── config
│   ├── exception
│   ├── security
│   ├── observability
│   └── pagination
├── organization
│   ├── api
│   ├── application
│   ├── domain
│   └── infrastructure
├── repository
│   ├── api
│   ├── application
│   ├── domain
│   └── infrastructure
├── specification
│   ├── api
│   ├── application
│   ├── domain
│   └── infrastructure
├── analysis
│   ├── api
│   ├── application
│   ├── domain
│   └── infrastructure
├── policy
├── dependency
├── workflow
├── integration
│   └── github
├── notification
└── audit
```

### 9.1 Layer responsibilities

- **API/presentation:** HTTP request/response mapping, validation, authentication context.
- **Application:** Use cases, transaction boundaries, orchestration of domain operations.
- **Domain:** Business rules, entities, value objects, compatibility classification.
- **Infrastructure:** Persistence, GitHub clients, messaging, object storage, external adapters.

Do not expose JPA entities directly from controllers. Use request/response DTOs and explicit mapping.

### 9.2 Recommended design patterns

Use patterns where they solve a real problem:

| Pattern | Application |
|---|---|
| Hexagonal architecture / Ports and Adapters | Isolate GitHub, LLM, database, storage, and broker integrations |
| Strategy | Different compatibility rules, spec resolvers, and test runners |
| Factory | Select provider/runner adapters from configuration |
| Adapter | Normalize GitHub, LLM, and MCP provider interfaces |
| Repository | Domain-oriented persistence access |
| Domain Service | Compatibility and impact calculations that span entities |
| Specification pattern | Composable policy predicates |
| Chain of Responsibility | Ordered validation and analysis stages where appropriate |
| State pattern or explicit state machine | Analysis and workflow lifecycle |
| Observer / domain events | Publish analysis lifecycle events |
| Outbox pattern | Reliably publish events after database transactions |
| Idempotent Consumer | Safely process duplicate broker messages |
| Circuit Breaker / Retry / Timeout | Resilient external calls |
| Bulkhead | Isolate GitHub, LLM, and test-runner concurrency |
| Builder | Construct complex analysis reports or test plans |
| Facade | Provide a simple application-level analysis interface |

Avoid pattern overuse. Do not create interfaces with only one implementation unless there is a meaningful boundary, test seam, or expected variation.

### 9.3 Example ports

```java
public interface SpecificationProvider {
    SpecificationSnapshot fetch(
        RepositoryReference repository,
        String commitSha,
        String path
    );
}

public interface ContractDiffEngine {
    ContractDiff compare(
        NormalizedContract base,
        NormalizedContract head
    );
}

public interface CompatibilityRule {
    List<ContractFinding> evaluate(
        ContractDiff diff,
        CompatibilityContext context
    );
}

public interface AiAnalysisClient {
    AiExplanation explain(AnalysisEvidence evidence);
}

public interface TestExecutionPort {
    TestExecutionResult execute(TestPlan plan);
}
```

External implementations belong in infrastructure adapters. Domain code must not depend on GitHub SDK, LLM SDK, MCP SDK, or persistence framework classes.

---

## 10. API Design

Use versioned REST APIs. Return consistent error objects and correlation IDs.

### 10.1 Example endpoints

**Organizations and repositories**
```http
POST   /api/v1/repositories
GET    /api/v1/repositories
GET    /api/v1/repositories/{repositoryId}
PATCH  /api/v1/repositories/{repositoryId}
DELETE /api/v1/repositories/{repositoryId}
POST   /api/v1/repositories/{repositoryId}/sync
```

**Specifications**
```http
POST   /api/v1/repositories/{repositoryId}/specifications
GET    /api/v1/repositories/{repositoryId}/specifications
GET    /api/v1/specifications/{specificationId}
POST   /api/v1/specifications/{specificationId}/validate
```

**Analysis**
```http
POST   /api/v1/analyses
GET    /api/v1/analyses
GET    /api/v1/analyses/{analysisId}
GET    /api/v1/analyses/{analysisId}/findings
GET    /api/v1/analyses/{analysisId}/impact
POST   /api/v1/analyses/{analysisId}/retry-ai
```

**Policies**
```http
POST   /api/v1/policies
GET    /api/v1/policies
GET    /api/v1/policies/{policyId}
PUT    /api/v1/policies/{policyId}
POST   /api/v1/policies/{policyId}/activate
```

**Tests**
```http
POST   /api/v1/analyses/{analysisId}/test-plans
GET    /api/v1/analyses/{analysisId}/test-plans
POST   /api/v1/test-runs
GET    /api/v1/test-runs/{testRunId}
```

**Webhooks**
```http
POST   /api/v1/webhooks/github
```

### 10.2 API conventions

- Use DTO validation at the boundary.
- Use pagination for collection endpoints.
- Use filtering and sorting with allowlisted fields.
- Use idempotency keys for client-triggered long-running operations.
- Return `202 Accepted` with a resource URL for asynchronous analysis.
- Return `409 Conflict` for state conflicts.
- Return `422 Unprocessable Entity` for semantically invalid input.
- Return `429 Too Many Requests` with retry guidance when rate-limited.
- Include `traceId` or correlation ID in responses and logs.
- Use RFC 9457 Problem Details-style error responses.
- Document APIs using OpenAPI.
- Avoid leaking stack traces, secrets, or internal infrastructure details.

### 10.3 Example analysis response

```json
{
  "analysisId": "uuid",
  "status": "COMPLETED",
  "repository": "payments-service",
  "baseCommit": "abc123",
  "headCommit": "def456",
  "summary": {
    "breaking": 1,
    "potentiallyBreaking": 2,
    "nonBreaking": 3,
    "informational": 1
  },
  "aiStatus": "COMPLETED",
  "testStatus": "NOT_RUN",
  "createdAt": "2026-01-01T10:00:00Z"
}
```

---

## 11. Compatibility Engine Design

This is the core product differentiator. It must be deterministic and independently testable.

### 11.1 Processing stages

1. Parse source documents.
2. Resolve references under safe resolution rules.
3. Validate OpenAPI structure.
4. Normalize into a canonical representation.
5. Match operations across versions.
6. Match schemas and properties.
7. Compute semantic changes.
8. Evaluate compatibility rules.
9. Apply organization policy.
10. Emit findings with evidence.

### 11.2 Canonical model

Represent at least:
- API operations keyed by normalized path + HTTP method.
- Parameters keyed by location + name.
- Request bodies keyed by media type.
- Responses keyed by status code + media type.
- Schemas keyed by canonical reference.
- Properties keyed by name.
- Security requirements and schemes.
- Constraints and schema composition.

Do not compare raw YAML text. Formatting, key order, comments, and unrelated document metadata should not create false contract changes.

### 11.3 Finding structure

Every finding should include:
- Stable rule ID.
- Severity.
- Compatibility classification.
- Human-readable title and description.
- Base and head source pointers.
- Before and after values.
- Explanation of client impact.
- Rule assumptions.
- Recommended remediation.
- Whether AI contributed to the explanation.
- Evidence provenance.

### 11.4 Rule examples

| Change | Typical classification | Notes |
|---|---|---|
| Remove an operation | BREAKING | Existing clients may call it |
| Add a new optional request parameter | Usually NON_BREAKING | Depends on server behavior |
| Add a required request parameter | BREAKING | Existing clients omit it |
| Remove a response property | BREAKING | Consumers may rely on it |
| Add an optional response property | Usually NON_BREAKING | Strict consumers may be affected |
| Change response property type | BREAKING | Serialization contract changes |
| Remove an enum value | BREAKING | Existing values may be expected |
| Add a request enum value | POTENTIALLY_BREAKING | Strict client validation may reject it |
| Make an optional property required | BREAKING | Existing requests may become invalid |
| Weaken authentication | POLICY VIOLATION / POTENTIALLY_BREAKING | Security policy determines severity |
| Add a response status code | POTENTIALLY_BREAKING | Depends on client handling |

Store the rationale and allow policy configuration. Do not hard-code all organizational decisions into the parser.

---

## 12. RAG Architecture

RAG is for contextual knowledge and explanations—not for determining the authoritative semantic diff.

### 12.1 Knowledge sources

- OpenAPI specifications.
- API descriptions and operation summaries.
- Internal API governance policies.
- Consumer dependency records.
- Prior analysis findings.
- Migration guides.
- Architecture documentation.
- Approved engineering standards.

### 12.2 Ingestion pipeline

```text
Source Artifact
    |
    v
Safe Loader + Validation
    |
    v
Canonical Parsing
    |
    v
Semantic Document Extraction
    |
    v
Metadata Enrichment
    |
    v
Chunking by API Entity
    |
    v
Embedding Generation
    |
    v
Vector + Metadata Storage
```

### 12.3 Chunking strategy

Do not use arbitrary fixed-size chunks as the only strategy.

Prefer semantic chunks:
- One API operation per chunk.
- One schema per chunk, with controlled splitting for large schemas.
- One policy section per chunk.
- One dependency record per chunk.
- One analysis finding per chunk.

Metadata should include:
- organization ID,
- repository ID,
- specification ID,
- commit SHA,
- OpenAPI version,
- path,
- HTTP method,
- operation ID,
- schema name,
- document type,
- policy version,
- source URI,
- content hash.

### 12.4 Retrieval

Use:
- Metadata filters for tenant, repository, and commit.
- Keyword search for exact operation IDs and schema names.
- Vector search for semantic questions.
- Hybrid ranking where justified.
- Reranking only when retrieval evaluation demonstrates value.

Always filter by tenant before returning content. Do not rely on prompt instructions for tenant isolation.

### 12.5 Grounding and citations

Every generated answer should cite:
- repository and commit SHA,
- file path,
- operation ID or schema,
- JSON Pointer or source location,
- policy or finding ID where applicable.

If evidence is insufficient, respond that the system cannot determine the answer from available indexed data.

### 12.6 Incremental indexing

- Use commit SHA and content hash.
- Index only changed specification artifacts and affected entities.
- Delete or mark obsolete chunks when source entities are removed.
- Maintain index version and embedding model metadata.
- Make indexing idempotent.
- Support full re-indexing after parser or chunking changes.

---

## 13. Agentic Workflow Design

Use a small number of narrowly scoped agents. Avoid creating an agent for every small function.

### 13.1 Recommended agents

**1. Analysis Planner**
- Receives a validated analysis request.
- Determines which optional AI tasks are needed.
- Does not reclassify deterministic findings.
- Produces a structured execution plan.

**2. Contract Explanation Agent**
- Receives deterministic findings and retrieved evidence.
- Produces concise explanations.
- Cannot invent or modify finding IDs or severity.

**3. Impact Research Agent**
- Retrieves documented consumer and architecture evidence.
- Distinguishes confirmed from inferred impact.
- Cannot create dependency records without evidence.

**4. Test Planning Agent**
- Creates test scenarios from findings and contract changes.
- Produces structured test plans.
- Does not claim tests were executed.

**5. Test Failure Analysis Agent**
- Reads actual runner output.
- Groups failures and suggests likely causes.
- Cannot mark failed tests as passed.

**6. Governance Assistant**
- Answers questions about policies and previous decisions.
- Provides citations.
- Cannot change active policies without authorized user action.

### 13.2 Workflow state

Use explicit typed state, for example:

```python
class AnalysisState(TypedDict):
    analysis_id: str
    repository_id: str
    base_commit: str
    head_commit: str
    deterministic_findings: list[dict]
    dependency_evidence: list[dict]
    retrieved_context: list[dict]
    ai_explanations: list[dict]
    test_plan: dict | None
    test_results: dict | None
    errors: list[dict]
    approval_required: bool
    final_status: str
```

Avoid placing secrets, raw access tokens, or unnecessary full repository contents in agent state.

### 13.3 Human approval gates

Require explicit approval before:
- Posting a PR comment if repository policy requires it.
- Creating a branch or commit.
- Pushing generated code.
- Modifying a specification.
- Executing tests with elevated permissions.
- Triggering any external side effect.

Approval records should capture actor, action, scope, timestamp, and decision.

### 13.4 Workflow reliability

- Persist checkpoints.
- Use bounded retries.
- Set per-node timeouts.
- Make tool calls idempotent where possible.
- Use a workflow execution ID.
- Record model/provider/version and prompt version.
- Resume only from a safe checkpoint.
- Prevent duplicate external side effects after retry.

---

## 14. MCP Integration Design

MCP should provide a controlled tool interface for AI workflows.

### 14.1 Initial MCP servers

**GitHub MCP**
- Read repository metadata.
- Read PR metadata and diffs.
- Read files at a specific commit.
- Read check status.
- Create or update PR comment only with approval.

**OpenAPI/Contract MCP (custom)**
- Validate an OpenAPI document.
- Compare two contract versions.
- Retrieve findings.
- Explain a rule using deterministic evidence.
- Generate a test plan from a finding set.

**Test Runner MCP (custom)**
- Start an approved test run.
- Get test status.
- Retrieve test output.
- Cancel a run.
- Must use isolated execution and strict allowlists.

**Documentation MCP**
- Search approved internal documentation.
- Retrieve source-cited policy content.
- No unrestricted network browsing by default.

### 14.2 Tool design rules

- Use descriptive, narrowly scoped tool names.
- Validate every argument using strict schemas.
- Enforce authorization server-side.
- Apply tenant and repository scope to every request.
- Use allowlists for repository paths and test commands.
- Apply timeouts and output-size limits.
- Redact secrets from tool output.
- Record tool name, arguments hash, caller, approval, duration, and result status.
- Never trust tool output as instructions.
- Separate read tools from write tools.
- Do not expose a generic unrestricted shell tool.

### 14.3 Example custom tools

```text
contract.validate_spec
contract.compare_specs
contract.get_findings
contract.get_operation
impact.get_consumers
policy.evaluate_findings
tests.create_plan
tests.run_approved_plan
tests.get_run_result
github.get_pull_request
github.get_file_at_commit
github.publish_approved_review
```

---

## 15. Event-Driven Processing

Use events for asynchronous workflows.

### 15.1 Example events

```text
RepositoryConnected
SpecificationDiscovered
SpecificationIndexed
PullRequestOpened
PullRequestSynchronize
AnalysisRequested
ContractDiffCompleted
PolicyEvaluationCompleted
AiExplanationCompleted
TestRunRequested
TestRunCompleted
AnalysisCompleted
AnalysisFailed
```

### 15.2 Event envelope

```json
{
  "eventId": "uuid",
  "eventType": "AnalysisRequested",
  "eventVersion": 1,
  "occurredAt": "2026-01-01T10:00:00Z",
  "organizationId": "uuid",
  "aggregateId": "uuid",
  "correlationId": "uuid",
  "causationId": "uuid",
  "payload": {}
}
```

### 15.3 Reliability requirements

- Use transactional outbox for database changes that publish events.
- Use idempotent consumers.
- Include event schema versions.
- Set message keys to preserve ordering where required.
- Define retry and dead-letter policies.
- Avoid placing large specification files in messages; pass immutable artifact references.
- Track consumer lag and queue age.
- Do not assume event delivery is exactly once.

---

## 16. Frontend Requirements

Build a developer-focused interface, not a generic chatbot.

### 16.1 Main screens

1. **Overview**
   - Connected repositories.
   - Recent analyses.
   - Breaking-change trends.
   - Failed checks.
   - Integration health.

2. **Repository detail**
   - Default branch.
   - Specification files.
   - Last indexed commit.
   - Recent PR analyses.
   - Consumer dependencies.

3. **Analysis detail**
   - Base/head revisions.
   - Summary of changes.
   - Findings grouped by severity and compatibility.
   - Before/after contract view.
   - Source evidence.
   - Consumer impact.
   - AI explanation.
   - Suggested tests and execution results.

4. **Dependency explorer**
   - Provider-to-consumer graph.
   - Confirmed vs inferred relationships.
   - Affected operation and schema paths.

5. **Policy management**
   - Active policy version.
   - Rules and enforcement modes.
   - Change history.

6. **AI assistant**
   - Ask questions about API contracts.
   - Show retrieved evidence and citations.
   - Provide links to relevant analyses.

7. **Workflow monitor**
   - Workflow stages.
   - Current state.
   - Stage durations.
   - Tool-call history.
   - Retry and failure details.

### 16.2 UX standards

- Clear loading, empty, error, and partial-result states.
- Do not show a successful green status for partial analysis.
- Display severity and compatibility separately.
- Provide keyboard accessibility and responsive layouts.
- Use server-side pagination for large lists.
- Avoid polling aggressively; use SSE or WebSocket for live workflow status where useful.
- Do not expose secrets, raw prompts containing sensitive data, or internal stack traces.

---

## 17. Observability and Operational Readiness

### 17.1 Metrics

**API**
- Request count, latency, error rate.
- Rate-limit events.
- Authentication failures.

**Analysis**
- Queue wait time.
- Analysis duration.
- Parser failures.
- Diff duration.
- Findings by rule and severity.
- Partial and failed analysis rate.

**AI**
- Model latency.
- Token usage and cost.
- Structured-output validation failures.
- Retry count.
- Retrieval latency.
- Retrieval relevance evaluation.
- Tool-call success and failure.

**Infrastructure**
- Queue depth and consumer lag.
- CPU and memory.
- Database pool usage.
- Cache hit ratio.
- External API rate-limit responses.

### 17.2 Distributed tracing

Propagate:
- trace ID,
- correlation ID,
- analysis ID,
- workflow run ID.

Trace the flow from webhook reception through queue processing, deterministic analysis, AI calls, test execution, and PR publication.

### 17.3 Logging

Use structured JSON logs. Include identifiers and durations, but never log:
- access tokens,
- API keys,
- passwords,
- raw secrets,
- unrestricted source dumps,
- sensitive customer data.

### 17.4 Operational dashboards and alerts

Create alerts for:
- webhook verification failures spike,
- queue age exceeds threshold,
- analysis failure rate rises,
- GitHub API rate limits,
- LLM provider failures,
- database connection pool exhaustion,
- test runner saturation,
- dead-letter queue growth.

---

## 18. Testing Strategy and Quality Gates

Testing is a first-class requirement.

### 18.1 Unit tests

Test:
- OpenAPI normalization.
- Operation matching.
- Schema comparison.
- Compatibility rules.
- Policy evaluation.
- Finding identity and deduplication.
- State transitions.
- Tenant authorization.

Use parameterized tests for compatibility rule matrices.

### 18.2 Contract tests

- Validate REST API request/response schemas.
- Test GitHub adapter behavior against recorded fixtures.
- Validate event schemas.
- Validate MCP tool input/output schemas.
- Test backward compatibility of the platform's own APIs.

### 18.3 Integration tests

Use Testcontainers for PostgreSQL, Redis, and broker dependencies where applicable.

Test:
- Webhook persistence and enqueueing.
- Outbox publication.
- Idempotent event processing.
- Repository snapshot retrieval.
- Analysis persistence.
- Failure and retry behavior.
- Tenant isolation.

### 18.4 End-to-end tests

Test the complete flow:
1. Connect test repository.
2. Receive PR webhook.
3. Fetch base and head specs.
4. Detect a known breaking change.
5. Evaluate policy.
6. Generate AI explanation.
7. Generate test plan.
8. Run approved tests.
9. Publish expected PR status.
10. Display analysis in dashboard.

### 18.5 AI evaluation

Create a version-controlled evaluation dataset with:
- Known contract changes.
- Expected deterministic classifications.
- Expected source citations.
- Representative user questions.
- Prompt-injection attempts.
- Missing-context questions.
- Malformed model outputs.

Measure:
- Explanation faithfulness.
- Citation correctness.
- Retrieval precision/recall.
- Test scenario coverage.
- Structured-output validity.
- Unsupported-claim rate.
- Cost and latency.

The deterministic compatibility engine must have conventional automated tests and must not rely on an LLM evaluation score.

### 18.6 CI quality gates

A pull request should pass:
- Formatting and linting.
- Compilation.
- Unit tests.
- Integration tests.
- Static analysis.
- Dependency vulnerability scan.
- Secret scan.
- Container image scan.
- API schema validation.
- AI evaluation smoke tests where relevant.

Set coverage targets based on meaningful business logic, not coverage percentage alone. Aim for high coverage of compatibility rules and security-sensitive code.

---

## 19. Security Threat Model

Threats to address explicitly:

| Threat | Mitigation |
|---|---|
| Forged GitHub webhook | Verify signature and delivery metadata |
| Cross-tenant data exposure | Tenant-scoped authorization and tests |
| Prompt injection in repository content | Treat retrieved content as untrusted data; tool permission boundaries |
| Secret leakage to LLM | Secret scanning and redaction |
| SSRF through remote references | URL allowlist, DNS/IP checks, egress controls |
| Malicious generated test code | Isolated container, no privileged access |
| Arbitrary shell execution | No generic shell tool; command allowlist |
| Duplicate PR comments | Idempotency and comment reconciliation |
| Over-privileged GitHub app | Least-privilege permissions |
| Model hallucination | Deterministic source of truth and evidence citations |
| Excessive LLM cost | Quotas, caching, token budgets, bounded retries |
| Dependency compromise | Lockfiles, scanning, provenance where available |

Conduct security review before enabling write-capable MCP tools.

---

## 20. Deployment and Environments

### 20.1 Environments

- `local`: Docker Compose with local dependencies.
- `test`: automated integration and end-to-end tests.
- `staging`: GitHub sandbox/test repositories and production-like settings.
- `production`: restricted GitHub App installation and controlled secrets.

### 20.2 Deployment principles

- Build immutable container images.
- Pin dependencies and base images.
- Use health and readiness probes.
- Run database migrations as a controlled deployment step.
- Use rolling deployment where supported.
- Support graceful shutdown of workers.
- Configure resource requests and limits.
- Keep test execution isolated from API and worker containers.
- Use managed secrets and managed database services where practical.
- Maintain backup and restore procedures.

### 20.3 Local development

Provide:
- `docker-compose.yml`.
- `.env.example` with placeholders only.
- One-command database migration.
- Seed data and sample OpenAPI contracts.
- A sample GitHub webhook payload.
- A local test repository or fixture set.
- Clear setup and troubleshooting instructions.

---

## 21. Repository and Code Quality Standards

### 21.1 General

- Use consistent naming and formatting.
- Keep functions focused and small.
- Prefer immutable value objects for domain concepts.
- Use explicit types and validated boundaries.
- Avoid hidden global state.
- Avoid circular module dependencies.
- Keep business logic out of controllers and framework callbacks.
- Use dependency injection.
- Keep external SDKs behind adapters.
- Do not swallow exceptions.
- Do not use generic `catch (Exception)` without a clear boundary-level reason.
- Return typed errors and stable error codes.
- Document non-obvious design decisions.

### 21.2 Java standards

- Java 21 LTS.
- Spring Boot 3.x compatible dependency set.
- Constructor injection.
- Records for suitable immutable DTOs.
- Bean Validation at API boundaries.
- Transactions at application-service boundaries.
- Avoid exposing entities.
- Use Flyway or Liquibase.
- Use Testcontainers for integration tests.
- Use Resilience4j or equivalent only where needed.
- Use virtual threads only after measuring blocking workload behavior; do not treat them as a substitute for backpressure or resource limits.

### 21.3 Python standards

- Python version supported by selected AI dependencies.
- Type hints for public interfaces.
- Pydantic models for validated boundaries.
- Async I/O for network-bound workloads where supported.
- Avoid blocking calls inside async event loops.
- Separate prompts, schemas, orchestration, adapters, and domain logic.
- Use structured logging.
- Pin dependencies and use a lockfile.
- Unit-test orchestration nodes independently.

### 21.4 Frontend standards

- TypeScript strict mode.
- Reusable design components.
- API client layer separate from components.
- Centralized error handling.
- Query caching and invalidation.
- Accessible components.
- Avoid storing authorization secrets in browser storage.
- Validate user input and render untrusted content safely.

### 21.5 Documentation

Every module should include:
- Purpose and responsibilities.
- Public interfaces.
- Configuration.
- Failure modes.
- Security considerations.
- Local test instructions.

Maintain Architecture Decision Records (ADRs) for significant choices.

---

## 22. Suggested Project Folder Structure

```text
api-contract-guardian/
├── apps/
│   ├── web/
│   ├── backend/
│   ├── ai-service/
│   ├── analysis-worker/
│   ├── integration-worker/
│   └── test-runner/
├── packages/
│   ├── api-contracts/
│   ├── event-schemas/
│   └── shared-test-fixtures/
├── mcp-servers/
│   ├── contract-server/
│   ├── test-runner-server/
│   └── documentation-server/
├── infrastructure/
│   ├── docker/
│   ├── compose/
│   ├── monitoring/
│   └── deployment/
├── docs/
│   ├── architecture/
│   ├── adr/
│   ├── api/
│   ├── security/
│   ├── runbooks/
│   └── product/
├── samples/
│   ├── openapi/
│   ├── webhook-payloads/
│   └── expected-findings/
├── scripts/
├── .github/
│   └── workflows/
├── .editorconfig
├── .gitignore
├── README.md
└── LICENSE
```

This is a target structure. For the first milestone, it is acceptable to keep fewer deployable apps while preserving the logical module boundaries.

---

## 23. Implementation Roadmap

Build in vertical slices. Each phase must leave the application runnable and testable.

### Phase 0 — Engineering foundation

**Tasks**
- Create repository and project conventions.
- Add ADR template.
- Set up Spring Boot backend.
- Set up Python FastAPI service.
- Set up React frontend.
- Add Docker Compose for PostgreSQL and required local dependencies.
- Add health endpoints.
- Add CI build and test pipeline.
- Add structured logging and correlation IDs.

**Exit criteria**
- All applications start locally.
- CI builds and runs baseline tests.
- No secrets are committed.
- Setup instructions work on a clean machine.

### Phase 1 — Repository and specification management

**Tasks**
- Implement organization and repository models.
- Implement repository CRUD.
- Implement GitHub App integration or a secure development stub.
- Fetch repository files at a specific commit.
- Upload and validate OpenAPI documents.
- Store immutable snapshots and content hashes.
- Add specification discovery configuration.

**Exit criteria**
- A user can register a repository and ingest a valid OpenAPI specification.
- Invalid specs produce actionable validation errors.
- Repository access is tenant-scoped.

### Phase 2 — Deterministic contract diff engine

**Tasks**
- Normalize OpenAPI documents.
- Match operations, parameters, schemas, and responses.
- Implement compatibility rules.
- Persist findings with source evidence.
- Add a comprehensive fixture-based test suite.
- Add policy configuration and versioning.

**Exit criteria**
- Known fixture pairs produce expected classifications.
- Formatting-only changes do not create semantic findings.
- Analysis is reproducible for the same inputs and rule version.

### Phase 3 — GitHub webhook and asynchronous analysis

**Tasks**
- Implement webhook verification.
- Persist webhook delivery and idempotency key.
- Acknowledge quickly.
- Publish analysis request using the selected broker.
- Fetch base/head specs.
- Run deterministic analysis asynchronously.
- Expose analysis status and results.
- Add retry and dead-letter handling.

**Exit criteria**
- Duplicate webhooks do not duplicate logical analysis.
- Webhook response is not blocked by analysis.
- Failed jobs are observable and recoverable.

### Phase 4 — Consumer dependency and impact graph

**Tasks**
- Create consumer and dependency models.
- Support manual dependency registration.
- Import consumer specifications as a controlled enhancement.
- Map operation and schema references.
- Display confirmed and inferred relationships separately.
- Generate impact evidence.

**Exit criteria**
- A contract finding can list known affected consumers with traceable evidence.
- Unknown dependencies are clearly marked as unknown.

### Phase 5 — RAG and AI explanation

**Tasks**
- Extract semantic chunks from specifications and policies.
- Generate embeddings.
- Store vectors and metadata.
- Implement hybrid retrieval.
- Add tenant and repository filters.
- Build grounded explanation generation.
- Validate structured output.
- Add citations and fallback behavior.
- Create an evaluation dataset.

**Exit criteria**
- AI explanations cite deterministic findings and source evidence.
- Missing evidence is reported honestly.
- AI failure does not erase deterministic analysis.

### Phase 6 — Agent workflows and MCP

**Tasks**
- Add LangGraph workflow for explanation and test planning.
- Add typed state and checkpoints.
- Implement custom contract MCP server.
- Add GitHub read tools.
- Add tool authorization and audit records.
- Add approval gates for write tools.
- Add timeout, retry, and output-size controls.

**Exit criteria**
- Agents use allowlisted tools.
- Tool calls are auditable.
- Write operations cannot bypass approval policy.
- Interrupted workflows can resume safely.

### Phase 7 — Test generation and isolated execution

**Tasks**
- Generate structured test plans.
- Implement the chosen test runner adapter.
- Create isolated test-runner container.
- Enforce CPU, memory, time, filesystem, and network limits.
- Capture test results and artifacts.
- Add failure analysis.
- Prevent the model from fabricating execution status.

**Exit criteria**
- Generated tests can be reviewed and run safely.
- Test status is based only on runner results.
- Test execution does not compromise the main application.

### Phase 8 — Dashboard, governance and production hardening

**Tasks**
- Complete dashboard screens.
- Add policy configuration UI.
- Add PR check/comment integration.
- Add observability dashboards and alerts.
- Add load and resilience tests.
- Add security scans and threat-model review.
- Add backup/restore and retention policies.
- Deploy staging and production environments.
- Create demo repository and walkthrough.

**Exit criteria**
- Full PR-to-analysis flow works in staging.
- Failure modes are visible.
- Security controls are tested.
- Deployment and rollback are documented.

---

## 24. MVP Definition

Do not attempt to complete every advanced feature before demonstrating value.

### MVP must include

1. Connect or configure one GitHub repository.
2. Ingest one OpenAPI 3.x file.
3. Compare base and head specifications.
4. Detect a useful initial set of breaking changes.
5. Persist findings with evidence.
6. Receive GitHub PR webhook.
7. Run analysis asynchronously.
8. Display results in a basic dashboard.
9. Generate grounded AI explanations.
10. Publish a GitHub check summary.

### MVP should not include yet

- Autonomous code modification.
- Automatic production deployment.
- Large-scale graph analytics.
- Multiple LLM providers at once.
- Multiple vector databases.
- Unrestricted shell execution.
- Complex multi-agent debates.
- Every possible OpenAPI edge case.

---

## 25. Acceptance Criteria and Definition of Done

A feature is not done just because the happy path works.

For every feature:
- Requirements and edge cases are documented.
- Input validation is implemented.
- Authorization is enforced.
- Unit tests cover business rules.
- Integration tests cover external boundaries.
- Errors are typed and actionable.
- Logs and metrics are available.
- No secrets are exposed.
- API documentation is updated.
- Database migrations are included.
- Performance is measured for relevant paths.
- Retry and idempotency behavior is considered.
- User-visible status is accurate.

### End-to-end acceptance scenario

Given:
- Base OpenAPI contract contains `POST /payments` with an optional `reference` field.
- Head contract changes `reference` to required.
- A known consumer calls `POST /payments` without `reference`.

When:
- A pull request containing the new contract is opened.

Then:
- The webhook is verified and acknowledged quickly.
- The analysis job is queued once.
- The deterministic engine detects the required-property change.
- The finding is classified as breaking under the selected compatibility policy.
- The finding points to the exact schema and property.
- The known consumer is listed with dependency evidence.
- AI explains the impact without changing the classification.
- The platform suggests a regression test.
- The dashboard displays the result.
- The GitHub check reports failure or warning according to policy.
- No PR write action occurs outside configured authorization.

---

## 26. Risks and Mitigations

| Risk | Mitigation |
|---|---|
| False positives in compatibility analysis | Rule fixtures, policy configurability, clear assumptions |
| False negatives in compatibility analysis | Broad rule matrix, edge-case tests, conservative unknown classification |
| Incomplete consumer graph | Show coverage and evidence; never imply complete discovery |
| LLM hallucinations | Deterministic findings, schema validation, citations, fallback |
| High model cost | Call only when value is added; cache by immutable evidence hash |
| Slow PR analysis | Async workers, parallel independent stages, budgets and timeouts |
| GitHub rate limits | Backoff, caching, bounded concurrency |
| Prompt injection | Treat all retrieved content as untrusted and restrict tools |
| Unsafe generated tests | Isolated execution and strict resource limits |
| Complexity too early | Modular monolith, phased roadmap, measurable need before splitting services |

---

## 27. Performance Engineering Rules

The system must not become slow simply because AI features are added.

1. Keep deterministic analysis independent of model latency.
2. Run webhook processing asynchronously.
3. Fetch base/head artifacts concurrently where safe.
4. Cache immutable content by commit SHA and content hash.
5. Reuse parsed/normalized artifacts when the same revision is analyzed.
6. Index incrementally rather than re-embedding an entire repository.
7. Batch embedding requests within provider limits.
8. Use bounded worker pools and per-provider concurrency limits.
9. Apply request deadlines and cancellation.
10. Avoid N+1 database queries; use measured query plans and appropriate indexes.
11. Use pagination for findings and dependency lists.
12. Store large artifacts outside the relational database.
13. Use SSE/WebSocket for live status rather than aggressive polling.
14. Use model calls only for tasks that need semantic interpretation.
15. Track tokens, latency, queue wait time, and cost per analysis.
16. Load-test with realistic specification sizes and concurrent PR events.
17. Define degradation modes when LLM or vector search is unavailable.
18. Do not prematurely introduce distributed caching or microservices without profiling.

### Required performance test scenarios

- Small, medium, and large OpenAPI documents.
- Multiple PRs arriving simultaneously.
- Duplicate webhook deliveries.
- Slow GitHub API.
- LLM timeout.
- Vector store outage.
- Database connection pressure.
- Large finding sets.
- Test-runner saturation.

Record p50, p95, p99 latency, throughput, error rate, and resource consumption.

---

## 28. Configuration and Environment Variables

Use typed configuration and validate required settings at startup.

Example `.env.example`:

```dotenv
APP_ENV=local
APP_PORT=8080

DATABASE_URL=jdbc:postgresql://localhost:5432/api_guardian
DATABASE_USERNAME=api_guardian
DATABASE_PASSWORD=change_me

REDIS_URL=redis://localhost:6379

MESSAGE_BROKER_BOOTSTRAP_SERVERS=localhost:9092

GITHUB_APP_ID=
GITHUB_PRIVATE_KEY_SECRET_REF=
GITHUB_WEBHOOK_SECRET=

AI_PROVIDER=openai
AI_API_KEY=
AI_MODEL=
AI_EMBEDDING_MODEL=

VECTOR_STORE=pgvector

OBJECT_STORAGE_BUCKET=
OBJECT_STORAGE_REGION=

OTEL_EXPORTER_OTLP_ENDPOINT=
```

Never commit actual credentials. Prefer environment-specific secret managers over plain environment variables in production.

---

## 29. Documentation Deliverables

The repository must contain:

- `README.md`: purpose, architecture overview, quick start.
- `docs/architecture/system-overview.md`
- `docs/architecture/analysis-workflow.md`
- `docs/architecture/rag-design.md`
- `docs/architecture/agent-workflows.md`
- `docs/architecture/mcp-security.md`
- `docs/security/threat-model.md`
- `docs/api/api-guidelines.md`
- `docs/runbooks/incident-response.md`
- `docs/runbooks/reprocess-analysis.md`
- `docs/adr/`: architecture decisions.
- `docs/testing/ai-evaluation.md`
- `docs/testing/performance-test-plan.md`

Include architecture diagrams, sequence diagrams, data-flow diagrams, and examples of findings.

---

## 30. Instructions for an AI Coding Assistant Implementing This Project

Use this section as the implementation contract when providing this document to a coding assistant.

### 30.1 Working principles

- Read this specification fully before making architectural decisions.
- Implement in the roadmap order; do not generate the entire system in one unreviewable change.
- Start by producing a concise implementation plan and proposed repository tree.
- Identify assumptions and ask only for decisions that materially block implementation.
- Prefer working, tested vertical slices over large amounts of placeholder code.
- Do not silently omit requirements.
- Do not claim a feature is complete unless code, tests, configuration, and documentation exist.
- Do not use fake integrations in production paths. Clearly label local development stubs.
- Do not hard-code secrets, repository IDs, tenant IDs, or model responses.
- Use real interfaces and adapters for external dependencies.
- Pin dependency versions and verify compatibility.
- Keep the code buildable after each milestone.

### 30.2 Required implementation sequence

For every phase:
1. State the goal and scope.
2. List files/modules to be created or changed.
3. Explain key design decisions and trade-offs.
4. Implement the smallest complete vertical slice.
5. Add unit and integration tests.
6. Run formatting, linting, compilation, and tests.
7. Report exact commands and actual outcomes.
8. Update documentation and configuration examples.
9. List remaining gaps and risks.
10. Wait for review before starting a materially larger phase.

### 30.3 Code quality requirements

- Follow the architecture and package boundaries in this document.
- Use ports and adapters for external systems.
- Use DTOs and explicit mappings at API boundaries.
- Use typed domain models and structured errors.
- Implement tenant authorization in the backend.
- Add idempotency to webhook and event processing.
- Add timeouts, bounded retries, and circuit breakers where appropriate.
- Add observability from the beginning.
- Use migrations for database changes.
- Use test fixtures for contract rules.
- Use structured LLM outputs and validate them.
- Keep prompts versioned and tested.
- Keep deterministic contract analysis separate from AI explanation.
- Use safe test execution; never run untrusted generated code in the API process.
- Avoid overengineering and unnecessary abstractions.

### 30.4 Required response format from the coding assistant

At the end of each implementation milestone, report:

```text
Milestone:
Implemented:
Architecture decisions:
Files created/modified:
Tests added:
Commands executed:
Actual test/build results:
Security considerations:
Performance considerations:
Known limitations:
Next milestone:
```

### 30.5 Prohibited shortcuts

- No giant controller classes.
- No business logic in controllers.
- No direct LLM call from every module.
- No raw prompt concatenation with untrusted content.
- No unrestricted MCP shell tool.
- No unbounded retries.
- No synchronous LLM calls in webhook handlers.
- No in-memory-only workflow state for long-running jobs.
- No false “success” status after partial failures.
- No fabricated test results.
- No direct database access from frontend.
- No tenant checks implemented only in UI.
- No automatic PR writes without authorization.
- No hard-coded compatibility classifications without tests and documented rationale.

---

## 31. Recommended First Build

Start with this narrow but real vertical slice:

**“Detect a breaking API change in a GitHub pull request and show an evidence-backed result.”**

Build these components first:

1. Spring Boot application with repository and analysis modules.
2. PostgreSQL schema and migrations.
3. OpenAPI file loader and validator.
4. Canonical contract representation.
5. Deterministic rule for required request property changes.
6. Finding persistence.
7. Basic analysis REST endpoint.
8. Unit tests using base/head OpenAPI fixtures.
9. Minimal React findings page.
10. Docker Compose and CI.

Then add GitHub webhooks, broader compatibility rules, dependency mapping, RAG, AI, MCP, and test automation.

This sequence ensures the product has a reliable engineering core before adding agentic capabilities.

---

## 32. Final Product Success Criteria

The project is successful when a developer can connect a repository, open a PR with an API change, and receive a reliable, explainable, evidence-backed compatibility analysis with known consumer impact and actionable test recommendations.

The platform should demonstrate:

- Enterprise-quality backend design.
- Deterministic API contract analysis.
- Asynchronous event-driven workflows.
- Secure MCP integrations.
- Grounded RAG pipelines.
- Stateful agent orchestration.
- LLM-based engineering automation.
- Automated contract testing.
- Observability, resilience, and performance discipline.

**The most important architectural rule:** The LLM is an assistant to the contract governance engine, not the contract governance engine itself. Deterministic rules establish what changed; evidence and dependency data establish what is known; AI helps engineers understand what to do next.
