# Tenant Security, Isolation and Usage Controls

> **Evaluation-branch documentation — 26 December 2026.** Validation copy for the workforce orchestrator scenario. This document describes the current implementation on `feat/tenant-auth-quotas`. It is not a production-readiness declaration. Issue #12 remains open; no production identity provider, email/SMS provider, AWS queue or deployment is configured.

## Architecture and trust boundaries

The service uses Spring Security's OAuth2 Resource Server support for stateless bearer-token authentication. When `notification.security.enabled=true` (the default), endpoint access is scope-gated:

- `POST /notifications` requires `SCOPE_notifications.write`.
- `GET /notifications/**` requires `SCOPE_notifications.read`.
- Other routes are denied by default.

The authenticated JWT's `tenant_id` claim is parsed as a UUID. The tenant must exist and be ACTIVE before service operations proceed. The client must not be allowed to choose a tenant by supplying an arbitrary request field or header.

When security is deliberately disabled for local development, `TenantContext` uses the configured local tenant ID. This mode must not be enabled in a deployed environment.

## Tenant data isolation

Tenant identity is applied at the service/repository boundary. The migration and implementation scope includes:

- Notification rows and status queries.
- Idempotency records, keyed by tenant, operation and idempotency key.
- Outbox events and dead-letter records.
- Per-tenant rate-limit and daily-usage buckets.

The integration suite exercises two tenants using the same idempotency key, cross-tenant read denial, tenant-scoped listing, and tenant-specific rate/usage behavior.

## Rate limits, quotas and replay behavior

- Rate limits use a per-tenant fixed UTC-minute bucket.
- Daily notification usage is tracked per tenant and UTC date.
- Rate-limit and quota failures return typed errors with retry timing.
- Replaying an identical idempotent request returns the original notification and does not consume a second daily quota unit.
- Reusing an idempotency key with a different payload is a conflict, not a new notification.

These controls are database-backed; they are not evidence of load-tested throughput or production-scale capacity.

## Data retention

The current configurable retention service redacts recipient/message payloads from terminal SENT/FAILED notifications after the configured terminal retention period (default 30 days), purges replayed dead-letter payloads after the configured period (default 14 days), and cleans old rate-limit and usage buckets. Retention settings and legal/privacy obligations must be reviewed for the actual deployment jurisdiction and business purpose before production use.

## Migration and rollout notes

- V9 introduces tenant records and backfills existing notifications/idempotency/outbox/dead-letter rows to the local development tenant.
- V10 adds per-tenant rate-limit and daily-usage buckets.
- V11 adds payload-redaction metadata and allows retained records to have payload fields cleared.

Before any production migration, rehearse the upgrade against a production-like database snapshot, verify backfill counts and foreign-key integrity, define rollback/forward-recovery, and obtain the separate production approval. This evaluation did not run a production migration.

## Verification evidence

The exact feature-branch head `067abaf69f24fad65fdebdb192146485efbfc4` passed Java 21 Maven CI run [#50068901499](https://github.com/mukundshandilya/notification-service/actions/runs/50068901499): 84 tests, zero failures, errors or skips. The run included API controller, security-controller and PostgreSQL tenant-isolation/quota integration tests.

## Known gaps before production acceptance

1. The feature branch is divergent from current `master` (39 commits ahead and 4 behind at the evaluation checkpoint). Reconcile/rebase and rerun exact-head CI before opening or merging a PR.
2. No real identity provider, production issuer/JWKS configuration, secret-manager integration, or deployment environment has been exercised.
3. The current JWK-set-only decoder path applies default timestamp validation but does not explicitly validate an expected issuer or audience. The security tests use Spring Security's MockMvc JWT request post-processor, so they validate authorization decisions but do not prove real token signature, issuer and audience validation. Add explicit issuer/audience configuration and decoder-level tests before production acceptance.
4. Rate-limit/quota tests prove deterministic functional behavior, not concurrency/load characteristics under high contention.
5. Retention defaults are implementation defaults, not an approved legal/privacy retention policy.

**Release position: HOLD.** Keep the implementation on its feature branch until the above gaps are resolved, code is reviewed against current master, exact-head CI passes, and production deployment/configuration receives explicit approval.
