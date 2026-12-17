# API idempotency contract

## Scope and identity

The current API has no authentication or tenant identity. Until the authentication/tenancy phase (#12), idempotency records use the explicit single-tenant scope `single-tenant-default`. This prevents pretending an arbitrary caller-supplied header is a trusted tenant identity. The schema includes `scope_id` and `operation` so an authenticated tenant/client resolver can replace the default scope in the later security phase.

The operation namespace is `CREATE_NOTIFICATION`. Keys are case-sensitive, trimmed, non-empty visible ASCII values up to 255 characters.

## Request fingerprint

The service computes a SHA-256 fingerprint from the normalized channel, trimmed recipient, and exact message content. Each field is length-prefixed before hashing to avoid delimiter ambiguity. The raw notification body and recipient are not written into the idempotency table.

## Response behavior

| Request | Result |
|---|---|
| No `Idempotency-Key` | Existing create behavior; no idempotency record |
| First request for key | Create one notification; return HTTP 200 and `Idempotency-Replayed: false` |
| Same key and same payload before expiry | Return the original notification ID and representation; HTTP 200 and `Idempotency-Replayed: true` |
| Same key and different payload before expiry | HTTP 409 Conflict; transaction creates no additional notification |
| Same key after expiry | Treat as a new operation and replace the idempotency record |

The API continues to return the current notification representation on replay. If a notification has advanced through its lifecycle since the original request, the returned status may therefore reflect its current state; the notification identity remains stable.

## Concurrency and transactions

The service creates the candidate notification and claims the unique idempotency tuple in one PostgreSQL transaction. The unique key is enforced by PostgreSQL. An `INSERT ... ON CONFLICT ... DO UPDATE ... WHERE expires_at <= request_time RETURNING` claim makes the first request win under concurrent submission and allows reuse after expiry. If a non-expired row already exists, the candidate row is deleted in the same transaction before the original record is returned or a payload-mismatch conflict is raised.

No in-memory map or JVM lock participates in correctness. A transaction rollback removes both the candidate notification and any idempotency claim made by that request.

## Retention

The replay window is 24 hours from the first accepted request. An expired key is eligible for reuse on its next request; the upsert replaces the record atomically. Expired records that are never reused may remain until a future cleanup job is added. The expiry index supports that cleanup. The record is linked to the notification with `ON DELETE CASCADE`.

## Security boundary

The default scope is appropriate only for the current single-tenant, unauthenticated API. Do not expose this API as a multi-tenant service until #12 derives scope from an authenticated principal/tenant context.
