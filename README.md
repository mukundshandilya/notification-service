# Notification Service

[![Java CI](https://github.com/mukundshandilya/notification-service/actions/workflows/java-ci.yml/badge.svg?branch=master)](https://github.com/mukundshandilya/notification-service/actions/workflows/java-ci.yml)

A Java 21 and Spring Boot backend foundation for creating and tracking notifications. The service currently exposes a REST API backed by PostgreSQL. It is being evolved incrementally toward a reliable, asynchronous notification platform.

> **Current maturity:** API with bounded pagination and Problem Details errors, payload-minimized responses, durable lifecycle, Flyway-managed persistence, database-backed idempotency, transactional outbox, optional AWS SQS publisher/worker, database-driven retries and audited DLQ operations with automated tests/CI. A real email/SMS provider, authentication and production deployment remain planned.

## What exists today

- Java 21, Spring Boot 3.5 and Maven.
- REST endpoints to create a notification, retrieve a summary by ID, and query notifications by status using bounded pagination.
- Stable Problem Details-style errors with error codes, timestamps, request paths and correlation IDs.
- Default response DTOs omit recipient addresses and message bodies; detailed payload retrieval is deferred until authorization is implemented.
- PostgreSQL persistence using Spring Data JPA and Flyway-managed schema migrations.
- PostgreSQL-backed idempotent notification creation with request fingerprinting, replay detection, payload-mismatch conflicts and a 24-hour key window.
- Transactional outbox: notification and versioned `notification.created` event commit atomically.
- Optional AWS SQS publisher using PostgreSQL leases/`SKIP LOCKED`, safe retries and the AWS SDK default credential provider chain.
- Bounded-concurrency SQS worker with durable processing leases, persistent fake-provider idempotency and graceful shutdown.
- Database-driven exponential retries with jitter, maximum-attempt terminal state and outbox-based retry dispatch.
- SQS redrive/DLQ capture with durable records, payload hashes and operator/ticket-audited replay tooling.
- Request validation and centralized exception handling.
- Request correlation through the `requestId` response header and logging MDC.
- Database credentials supplied through environment variables rather than committed source configuration.
- Logging designed to avoid writing notification message bodies and recipient details.
- Automated test foundation: JUnit 5, Mockito, AssertJ, Spring Boot Test/MockMvc and PostgreSQL Testcontainers.
- GitHub Actions Maven verification workflow.

The default provider is a persistent fake used for integration testing. SQS publishing and worker consumption are opt-in; no real email/SMS provider or production queue is configured.

## Technology stack

| Area | Technology |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 3.5 |
| API | Spring Web, Jakarta Bean Validation |
| Persistence | Spring Data JPA, Hibernate |
| Database | PostgreSQL |
| Schema migrations | Flyway |
| Build | Maven |
| Unit and web tests | JUnit 5, Mockito, AssertJ, MockMvc |
| Database integration tests | Testcontainers PostgreSQL |
| Messaging | AWS SDK for Java 2.x SQS |
| Messaging integration tests | Testcontainers LocalStack |
| Provider test adapter | Persistent fake provider with PostgreSQL idempotency |
| CI | GitHub Actions |

## Architecture (current)

```text
Client
  |
  v
Spring Boot REST API
  |-- request validation
  |-- request correlation / safe logging
  |-- controller and service layers
  |
  v
Spring Data JPA
  |
  v
PostgreSQL
```

The current optional asynchronous path is:

```text
REST API
  |
  | one PostgreSQL transaction
  +--> notification
  +--> idempotency record (when key supplied)
  +--> outbox event
           |
           v
     SQS publisher
           |
           v
       AWS SQS
           |
           v
     bounded worker
           |
           v
  notification claim + provider adapter
           |
           v
  provider outcome / notification state
           |
           +--> RETRY_SCHEDULED --> retry scheduler --> outbox --> main SQS
           |
           +--> DEAD_LETTERED --> outbox --> SQS DLQ --> durable capture/audit
```

The fake provider is enabled by default for tests. No real email/SMS provider or production queue is configured, and no AWS stack has been deployed. See the [engineering roadmap](docs/ENGINEERING_ROADMAP.md).

## API

Base path: `/notifications`

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/notifications` | Create a notification record |
| `GET` | `/notifications/{id}` | Retrieve a notification by ID |
| `GET` | `/notifications/status?status=PENDING&page=0&size=20` | Retrieve a bounded page of notification summaries |

The status query accepts `PENDING`, `QUEUED`, `PROCESSING`, `SENT`, `RETRY_SCHEDULED`, `FAILED`, and `DEAD_LETTERED`. Pagination is zero-based (`page`, default 0), defaults to 20 items, and is capped at 100. Results are always ordered by `createdAt DESC, id DESC`. The create request accepts an optional `channel` (`EMAIL` or `SMS`); it defaults to `EMAIL`. An optional `Idempotency-Key` header makes repeated POST requests safe. Create, get-by-ID and list responses contain summary metadata only; they do not return recipient or message content. Detailed payload retrieval is deferred until authenticated authorization is available.

### Create notification example

```http
POST /notifications
Content-Type: application/json
```

```json
{
  "recipient": "user@example.com",
  "message": "Your notification message"
}
```

The API returns a summary containing the notification ID, status, channel, timestamps and attempt count. It deliberately omits the recipient and message body. The notification and its outbox event commit atomically. When the optional SQS publisher and worker are enabled and configured, the event is consumed and processed by the configured provider. The default provider is a persistent fake; no real email/SMS provider is configured. With an `Idempotency-Key`, the first request returns `Idempotency-Replayed: false`; a same-key/same-payload replay returns the original notification with `Idempotency-Replayed: true`; reusing a live key with a different payload returns HTTP 409. Keys are scoped to the current single-tenant default scope until authenticated tenant identity is introduced in roadmap issue #12. The replay window is 24 hours.

See [API Contracts](docs/API_CONTRACTS.md) for the paginated response example, stable error schema, error codes and response privacy rules. Errors use `application/problem+json` with `code`, `timestamp`, `path` and `correlationId` in addition to standard Problem Details fields.

## Prerequisites

- JDK 21
- Docker (required for PostgreSQL and LocalStack Testcontainers integration tests)
- PostgreSQL for running the application locally
- Maven Wrapper included in the repository

## Local development

### 1. Start PostgreSQL

Create a local database (the default connection URL expects a database named `mydb`) and a local development user with appropriate privileges.

### 2. Configure environment variables

The application reads the following settings:

| Variable | Required | Default |
|---|---|---|
| `DB_URL` | No | `jdbc:postgresql://localhost:5432/mydb` |
| `DB_USERNAME` | No | `dev` |
| `DB_PASSWORD` | Yes | No default |
| `AWS_REGION` | No | `us-east-1` |
| `AWS_SQS_ENDPOINT` | No | Empty (set for a local SQS-compatible endpoint) |
| `SQS_QUEUE_URL` | Required only when publisher or worker is enabled | Empty |
| `SQS_DLQ_QUEUE_URL` | Required for exhausted-delivery DLQ publishing/capture | Empty |
| `NOTIFICATION_DLQ_CAPTURE_ENABLED` | No | `false` |
| `MAX_RETRY_ATTEMPTS` | No | `3` |
| `RETRY_BASE_DELAY_MS` | No | `1000` |
| `RETRY_MAX_DELAY_MS` | No | `30000` |
| `RETRY_JITTER_ENABLED` | No | `true` |
| `RETRY_SCHEDULER_DELAY_MS` | No | `1000` |
| `OUTBOX_PUBLISHER_ENABLED` | No | `false` |
| `NOTIFICATION_WORKER_ENABLED` | No | `false` |
| `NOTIFICATION_WORKER_CONCURRENCY` | No | `4` |
| `NOTIFICATION_WORKER_WAIT_TIME_SECONDS` | No | `10` |
| `NOTIFICATION_WORKER_VISIBILITY_TIMEOUT_SECONDS` | No | `120` |
| `NOTIFICATION_PROVIDER_TYPE` | No | `fake` |
| `DLQ_REPLAY_ENABLED` | No | `false` (admin profile only) |
| `DLQ_REPLAY_ID` | Required for manual replay | No default |
| `DLQ_REPLAY_OPERATOR` | Required for manual replay | No default |
| `DLQ_REPLAY_TICKET` | Required for manual replay | No default |

PowerShell:

```powershell
$env:DB_URL = "jdbc:postgresql://localhost:5432/mydb"
$env:DB_USERNAME = "dev"
$env:DB_PASSWORD = "<your-local-database-password>"
./mvnw spring-boot:run
```

Bash:

```bash
export DB_URL="jdbc:postgresql://localhost:5432/mydb"
export DB_USERNAME="dev"
export DB_PASSWORD="<your-local-database-password>"
./mvnw spring-boot:run
```

Keep credentials in local environment configuration or a secret manager. Do not commit passwords, production secrets, or local environment files. If a credential was ever used against a shared or reachable database, rotate it at the database; removing it from the current source file does not remove it from Git history.

### 3. Run the application

```bash
./mvnw spring-boot:run
```

The service starts using the configured PostgreSQL connection. Flyway applies versioned migrations on startup; Hibernate validates the resulting schema and does not mutate it. Existing databases created by the earlier Hibernate-managed schema are baselined at version 0; the idempotent initial migration preserves or creates the notification table before the upgrade migration runs. Back up existing data before applying schema changes.

## Testing and verification

Run the complete Maven verification lifecycle:

```bash
./mvnw verify
```

The test foundation includes:

- **Unit tests:** JUnit 5, Mockito and AssertJ for isolated business logic.
- **Web/API tests:** Spring Boot Test and MockMvc for HTTP behavior and validation.
- **Persistence integration tests:** PostgreSQL Testcontainers for database-backed behavior.
- **Messaging integration tests:** LocalStack SQS for publish, receive, acknowledgement and recovery paths.
- **CI:** GitHub Actions runs Maven verification on relevant branch and pull-request changes, then publishes total, passed, failed, errored and skipped test counts in the workflow run summary (including when verification fails, if Maven reports were produced).

Docker must be available for tests that start PostgreSQL through Testcontainers. A successful local test run should be followed by checking the CI result for the exact commit under review.

## Reliability and security principles

- PostgreSQL is the durable source of truth for notification records.
- Do not log message bodies, credentials, or unnecessary recipient PII.
- Keep database credentials outside source control.
- Correlate requests with a validated request ID and clear diagnostic context after each request.
- Generate persisted timestamps from an injected `Clock` configured to UTC; tests use a fixed clock to verify deterministic timestamp behavior.
- Prefer database constraints and transactions over in-memory correctness mechanisms.
- Flyway owns schema evolution; Hibernate runs with `ddl-auto=validate`.
- Notification timestamps use UTC `Instant` values stored as PostgreSQL `timestamptz`.
- Lifecycle state changes go through the entity transition guard; terminal states cannot be reopened except through the audited operator-approved dead-letter replay path.
- Treat queue and external-provider delivery as at-least-once; workers use database claims and provider idempotency where supported.
- Do not claim exactly-once delivery to an external provider.

## Roadmap

The planned delivery sequence is tracked in [docs/ENGINEERING_ROADMAP.md](docs/ENGINEERING_ROADMAP.md) and the repository's GitHub issues.

1. Secure configuration, safe logging and request correlation.
2. Test framework and required CI.
3. Durable notification lifecycle and database migrations.
4. Database-backed idempotent API creation.
5. Transactional outbox and SQS publishing.
6. Idempotent worker and provider abstraction (fake provider delivered; real provider pending).
7. Retry policy, redrive and DLQ recovery (Issue #10 complete).
8. Pagination and stable error contracts (Issue #11 implementation); authentication, tenancy and usage controls follow in Issue #12.
9. Metrics, tracing, health checks and runbooks.
10. Containerization and deployment pipeline.

The lifecycle state model and its transition table are documented in [Notification Lifecycle](docs/NOTIFICATION_LIFECYCLE.md). The pagination, response minimization and Problem Details contract are documented in [API Contracts](docs/API_CONTRACTS.md). The request replay and key-retention contract is documented in [API Idempotency](docs/API_IDEMPOTENCY.md). The transactional outbox, event schema, publisher leases and SQS assumptions are documented in [Outbox and SQS](docs/OUTBOX_AND_SQS.md). Worker acknowledgement, provider idempotency and delivery ambiguity are documented in [SQS Worker and Providers](docs/SQS_WORKER_AND_PROVIDERS.md). Retry ownership, SQS redrive, DLQ diagnosis and audited replay steps are documented in the [Retry and DLQ Runbook](docs/RETRY_AND_DLQ.md).

Features will be marked implemented only when code and meaningful tests exist. External integration and deployment claims require their own verification.

## Contributing

Keep changes focused, add tests for success and failure paths, update this README and the engineering roadmap when behavior or setup changes, and ensure `./mvnw verify` passes before proposing a merge.
