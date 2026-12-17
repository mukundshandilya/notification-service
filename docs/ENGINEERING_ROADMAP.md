# Notification Service — Engineering Roadmap

## Product objective

Build this repository into a credible, production-oriented notification platform and flagship backend engineering case study.

The project should demonstrate:

1. Enterprise-grade Java 21 and Spring Boot engineering.
2. Distributed systems and asynchronous processing.
3. AWS architecture and operational reliability.
4. Database consistency and durable idempotency.
5. Production-oriented testing, observability and security.

This roadmap distinguishes the current implementation from the target design. A capability must not be described as implemented until it exists in code and has meaningful tests; deployment claims additionally require a verified deployed environment.

## Current baseline (master snapshot reviewed 2026-12-17)

- Java 21, Spring Boot 3.5.0, Maven.
- Spring Web, Jakarta Validation, Spring Data JPA, Flyway migrations and PostgreSQL driver.
- API on `master` supports creating a notification, retrieving by ID and retrieving notifications by status; pagination and summary-only responses are being implemented for Issue #11 on `feat/pagination-problem-details`.
- Notification persistence includes channel, lifecycle status, attempt count, retry time, sanitized error metadata, provider message ID, sent timestamp, and created/updated UTC instants.
- Flyway V1-V7 migrations support fresh databases, baseline/upgrade of the earlier Hibernate-created notification table, durable idempotency, transactional outbox, delivery leases and provider idempotency; Hibernate now uses `ddl-auto=validate`.
- Notification creation writes a versioned outbox event in the same PostgreSQL transaction. An optional AWS SDK SQS publisher claims events with `FOR UPDATE SKIP LOCKED` leases, propagates correlation/trace context, and retries failed sends; it is disabled until a queue URL is configured.
- Notification creation supports PostgreSQL-backed idempotency keyed by scope/operation/key, SHA-256 payload fingerprints, 24-hour replay semantics, HTTP 409 on payload mismatch and atomic concurrency handling. Until authentication/tenancy (#12), the scope is explicitly single-tenant default.
- PR #19 merged the durable lifecycle and migration foundation into `master` as `6de0e0e` after Java 21 Maven verification passed on the exact PR head, including PostgreSQL Testcontainers coverage for fresh schema, legacy upgrade, constraints and indexes.
- Basic DTO/mapper/service/repository separation exists.
- A servlet filter creates/propagates requestId and places it in SLF4J MDC.
- Basic controller validation and exception handling exist.
- Current `master` includes durable lifecycle persistence, PostgreSQL-backed idempotency, transactional outbox/SQS publishing, an opt-in bounded-concurrency SQS worker with durable processing leases and a persistent fake provider, database-driven retries with bounded exponential backoff/jitter, SQS redrive/DLQ capture and operator/ticket-audited replay. Publisher, worker and DLQ capture are configuration-gated and require queue URLs; this is not evidence of a deployed AWS environment. A real email/SMS provider, tenant authentication, pagination, full observability and deployment remain planned or in progress.
- The original placeholder AppTest has been replaced by a JUnit 5 test foundation with service unit tests, MockMvc tests, PostgreSQL Testcontainers tests and Java 21 Maven CI. PR #16 was merged into `master` on 2026-12-17 as commit `86a7767`; the master Java CI run passed.
- PR #18 (`feat/security-config-logging-master`) merged into `master` as `1dc650c` after Java 21 Maven verification passed on the final PR head. It provides environment-backed database configuration, safer logging, correlation ID validation, MDC cleanup, and an injectable UTC clock with deterministic tests. The previously committed credential was confirmed by the user to have been used only for local development; no shared-environment rotation was required. PR #17 remains closed as superseded.

## Test strategy

Use a layered testing strategy rather than relying on a single test type.

| Layer | Framework | Responsibility |
|---|---|---|
| Unit | JUnit 5 + Mockito + AssertJ | Service/business logic, state transitions, retry decisions |
| Web/API slice | Spring Boot Test + MockMvc | HTTP contracts, validation, status codes, exception responses |
| Persistence integration | Testcontainers PostgreSQL | JPA mappings, migrations, constraints, transactions, concurrent idempotency |
| AWS boundary integration | LocalStack or isolated AWS test account | SQS publishing/consumption, redrive and visibility-timeout behavior |
| Build gate | Maven Surefire/Failsafe + GitHub Actions | Run unit/integration suites and fail PRs on regressions |

### Test conventions

- Use JUnit Jupiter (JUnit 5); do not introduce JUnit 3/4 test classes.
- Use Mockito for isolated unit tests and AssertJ for readable assertions.
- Use MockMvc for controller tests without starting a real HTTP server.
- Use Testcontainers PostgreSQL for tests that need real database semantics.
- Keep tests deterministic: fixed/injected Clock, controlled retries and no real provider sends.
- Name tests by behavior, e.g. `sameIdempotencyKeyAndPayloadReturnsOriginalResult`.
- Test both successful paths and failure/duplicate/concurrency paths.
- Keep unit tests fast; mark infrastructure-backed integration tests distinctly when useful.
- Do not mock PostgreSQL behavior when validating uniqueness, locking, transaction isolation or migrations.

## Target architecture (evolve incrementally)

```text
Client
  |
  v
Spring Boot API
  |-- authentication / tenant context
  |-- validation / rate limits
  |-- idempotency key
  |
  v
PostgreSQL transaction
  |-- notification
  |-- idempotency record
  |-- outbox event
  |
  v
Outbox publisher ---> AWS SQS ---> Notification worker
                                  |-- state claim / deduplication
                                  |-- template rendering
                                  |-- provider adapter
                                  |-- delivery outcome
                                  v
                              PostgreSQL

Failures: bounded retry policy -> SQS redrive policy -> DLQ
Operations: metrics, traces, structured logs, dashboards, runbooks
```

Start as a modular monolith. Do not split into microservices until there is a demonstrated deployment, scaling, ownership or fault-isolation need.

## Engineering principles

- PostgreSQL is the durable source of truth for notification state.
- Assume at-least-once queue delivery; make consumers safe under duplicates.
- Use database constraints and transactions for correctness, not in-memory locks.
- Use a transactional outbox to close the database-commit/queue-publish gap.
- Define one clear owner for retries; avoid overlapping application and SQS retry loops.
- Do not claim exactly-once external delivery. Provider acceptance and local persistence can become ambiguous when a worker crashes between the two.
- Do not log message bodies, credentials or unnecessary recipient PII.
- Use UTC instants and injectable clocks.
- Use schema migrations for controlled database evolution.
- Treat observability, security, tests and runbooks as product features.
- Keep configuration externalized and use least-privilege cloud identity.
- Keep API contracts explicit and backward-compatible where practical.

## Delivery sequence

| Phase | Outcome | GitHub issue |
|---|---|---|
| 0 | Secure config, safe logs, request correlation, UTC time | #4 |
| 1 | JUnit 5 test framework, layered tests and required Maven CI | #5 |
| 2 | Durable lifecycle model and migrations | #6 |
| 3 | PostgreSQL-backed idempotent API creation | #7 |
| 4 | Transactional outbox and SQS publisher | #8 |
| 5 | Idempotent SQS consumer and provider abstraction | #9 |
| 6 | Retry strategy, redrive and DLQ recovery | #10 |
| 7 | Pagination and stable error contracts | #11 |
| 8 | Authentication, tenancy, quotas and rate limits | #12 |
| 9 | Metrics, tracing, health and runbooks | #13 |
| 10 | Containerization and deployment pipeline | #14 |
| Cross-cutting | Architecture docs, ADRs and failure-mode guide | #15 |

Work in order where dependencies require it. The issue numbers express the planned backlog, not proof of completion.

## Definition of done

A feature is complete only when:
- The behavior is implemented and documented.
- Unit tests cover decision logic and edge cases.
- Integration tests cover persistence, transactions or AWS boundary behavior where relevant.
- Failure and duplicate scenarios are tested.
- Logs/metrics/traces expose useful operational evidence without leaking sensitive data.
- Configuration and operational impact are documented.
- CI passes on the exact commit.
- README/capability matrix reflects the actual state.

## Repository maturity labels

Use these terms consistently:
- **Implemented** — code exists.
- **Tested** — meaningful automated tests pass.
- **Integrated** — relevant external boundaries are exercised.
- **Deployed** — a real environment and smoke test are verified.
- **Planned** — not yet implemented.

## Learning and interview value

For each major feature, capture:
1. The engineering invariant/problem.
2. The design and alternatives considered.
3. Failure modes and trade-offs.
4. Tests proving the behavior.
5. Operational signals and recovery procedure.
6. A concise explanation suitable for a senior backend/system-design interview.

The objective is not to maximize tool count or microservice count. It is to demonstrate correctness, reliability and engineering judgment.


## Active delivery status (2026-12-17, verified against GitHub)

| Work item | Branch / PR | Current state | Exit criteria |
|---|---|---|---|
| Test foundation (#5) | PR #16 | **Merged** into `master` as `86a7767`; Java 21 Maven verify passed on master | Complete |
| Security/config/logging (#4) | PR #18 | **Merged** into `master` as `1dc650c`; Java 21 Maven verification passed on final PR head | Complete |
| Durable lifecycle and migrations (#6) | PR #19 | **Merged** into `master` as `6de0e0e`; exact PR head passed Java 21 Maven CI and PostgreSQL Testcontainers fresh/upgrade tests | Complete |
| Database-backed idempotency (#7) | PR #20 | **Merged** into `master` as `b26722e`; exact PR head passed Java 21 Maven CI and PostgreSQL replay/mismatch/concurrency/expiry tests | Complete |
| Transactional outbox and SQS publisher (#8) | PR #21 | **Merged** into `master` as `9801678`; exact PR head passed Java 21 Maven CI, PostgreSQL atomicity/lease tests and LocalStack SQS send/recovery tests | Complete |
| Idempotent SQS consumer and provider adapter (#9) | PR #22 | **Merged** into `master` as `742180e`; exact PR head passed Java 21 Maven CI, 50 tests, PostgreSQL delivery claims and LocalStack end-to-end worker/fake-provider tests | Complete |
| Retry policy, retry scheduler, SQS redrive, DLQ capture and audited replay (#10) | PR #23 | **Merged** into `master` as `47e4196`; exact PR head passed Java 21 Maven CI, 66 tests, PostgreSQL V1-V7 and LocalStack retry/redrive/capture/replay tests | Complete |
| Pagination and stable API errors (#11) | `feat/pagination-problem-details` | Implementing bounded page/size status queries, deterministic createdAt/id ordering, a composite index, Problem Details errors with correlation metadata, and summary DTOs that omit recipient/message payloads | Require green Java 21 CI, PostgreSQL pagination/index tests, MockMvc coverage for limits/empty results/invalid filters/error shape, API contract docs and reviewable PR before merge |

| Authentication, tenant isolation and usage controls (#12) | Issue #12 | Planned | Authentication, tenant scoping, quotas and rate limits |
| Metrics, tracing, health and runbooks (#13) | Issue #13 | Planned; Issue #10 adds a focused retry/DLQ runbook | Metrics, traces, health checks and operational documentation |
| Containerization and deployment pipeline (#14) | Issue #14 | Planned | Reproducible container and verified deployment pipeline |
| Architecture decisions and failure-mode guide (#15) | Issue #15 | Planned | ADRs, diagrams and documented failure modes |

PR #17 is closed and superseded by PR #18. PR #18 starts from the current `master` baseline and contains no duplicate test-framework changes. Never rewrite published Git history as a substitute for credential rotation.
