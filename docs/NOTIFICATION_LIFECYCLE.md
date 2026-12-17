# Notification lifecycle and persistence contract

## Purpose

The notification row is the durable record of the requested work and its delivery progress. PostgreSQL is the source of truth. Queue delivery is at-least-once; the lifecycle must tolerate duplicate work and must not imply exactly-once external delivery.

## Persisted fields

| Field | Meaning |
|---|---|
| `channel` | Delivery channel: `EMAIL` or `SMS`; defaults to `EMAIL` for existing API clients |
| `status` | Current lifecycle state |
| `attempt_count` | Number of delivery attempts recorded; starts at zero |
| `next_attempt_at` | Earliest scheduled retry instant, otherwise null |
| `last_error_code` | Stable, non-sensitive failure category |
| `last_error_detail` | Sanitized diagnostic detail; never store message bodies, credentials or unnecessary recipient data |
| `created_at`, `updated_at` | UTC instants |
| `sent_at` | Time the provider accepted the notification; set only on transition to `SENT` |
| `provider_message_id` | Provider's opaque message identifier, when available |

The migration changes legacy timestamp columns from timestamp-without-time-zone to `timestamptz`, interpreting existing values as UTC. Existing null message values are backfilled to an empty string; timestamps are backfilled from the migration time where missing. Recipient is required and existing rows must satisfy that requirement.

## States and transitions

| Current state | Allowed next states |
|---|---|
| `PENDING` | `QUEUED`, `FAILED` |
| `QUEUED` | `PROCESSING`, `FAILED`, `DEAD_LETTERED` |
| `PROCESSING` | `SENT`, `RETRY_SCHEDULED`, `FAILED`, `DEAD_LETTERED` |
| `RETRY_SCHEDULED` | `QUEUED`, `PROCESSING`, `FAILED`, `DEAD_LETTERED` |
| `SENT` | terminal |
| `FAILED` | terminal |
| `DEAD_LETTERED` | terminal |

The application entity guards transitions. PostgreSQL constraints independently restrict stored status/channel values, non-negative attempt counts and the requirement that a sent notification has a sent timestamp. The database cannot enforce the full transition graph with a simple row check; transition enforcement remains in the domain model until concurrent worker claims are introduced and guarded with transactional SQL in later phases.

## Migration strategy

- `V1` describes the legacy table shape for a new empty database.
- Existing pre-Flyway installations are baselined at version 0; idempotent `V1` leaves an existing notification table intact (or creates it if absent), then `V2` upgrades it in place.
- New databases run V1 followed by V2.
- Hibernate uses `ddl-auto=validate`; it must not mutate schema.
- Back up an existing database before applying migrations. Validate the baseline assumption against the deployed schema before using this migration path outside local development.

## Scope boundary

This phase establishes the durable data contract and state-transition model. It does not yet implement queue publishing, provider delivery, retry scheduling, dead-letter processing, or concurrency-safe worker claims. Those are subsequent roadmap items.
