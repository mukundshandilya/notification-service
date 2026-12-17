# Transactional outbox and SQS contract

## Atomic acceptance

A `notification.created` outbox event is inserted in the same PostgreSQL transaction as its notification. If the notification transaction rolls back, the outbox row rolls back too. For an idempotent replay, no second notification or outbox event is created. PostgreSQL enforces one `notification.created` event per notification.

## Event envelope

The SQS message body is versioned JSON:

```json
{
  "eventId": "UUID",
  "eventType": "notification.created",
  "schemaVersion": 1,
  "notificationId": 123,
  "correlationId": "request-correlation-id",
  "traceparent": "00-...",
  "occurredAt": "2026-12-17T10:00:00Z"
}
```

The message intentionally carries a notification reference rather than recipient/message content. A future consumer loads the notification by ID from the durable store. This keeps PII out of SQS message bodies and queue logs. Consumers must treat SQS as at-least-once and deduplicate using `eventId` / notification identity.

## Publisher behavior

- Publisher claims due rows in short PostgreSQL transactions using `FOR UPDATE SKIP LOCKED`.
- Claimed rows move to `IN_PROGRESS` with a lease expiry and lock token. Expired leases are reclaimable after a publisher crash.
- SQS send occurs outside the database transaction.
- The row moves to `PUBLISHED` only after SQS confirms success.
- On failure, the row returns to `PENDING`, records a safe error category and gets an exponential retry delay.
- If SQS accepts a message but the process crashes before marking the row published, the lease eventually expires and the message may be sent again. This is expected; consumers must be idempotent.

The publisher is disabled by default. Enable it only after setting a real queue URL and region. AWS credentials are resolved through the AWS SDK for Java 2.x default provider chain (environment, shared config, web identity, ECS/EC2 role, etc.); never configure static production credentials in application properties.

## Queue assumptions

Use a standard SQS queue, not FIFO, because ordering is not required and duplicate delivery is expected. Recommended starting configuration:

| Setting | Standard queue | DLQ (later phase) |
|---|---:|---:|
| Visibility timeout | 60 seconds (consumer phase) | N/A |
| Message retention | 4 days | 14 days |
| Receive wait time | 20 seconds (consumer phase) | N/A |
| Redrive max receives | N/A | 5 |

The outbox publisher lease is 30 seconds and its retry delay is exponential from 5 seconds up to 5 minutes. The queue URL and region are deployment configuration, not committed values. The actual DLQ redrive policy and consumer visibility extension are completed in the retry/DLQ phase (#10).

## Testing

PostgreSQL Testcontainers verifies atomic outbox persistence and claim/recovery state. LocalStack SQS verifies a real SDK send/receive path without an AWS account. Failure injection verifies that a failed send leaves a retryable row that a later publisher can successfully publish.
