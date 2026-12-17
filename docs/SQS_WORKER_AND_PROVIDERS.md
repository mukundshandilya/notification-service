# SQS worker and provider delivery contract

## Worker lifecycle

The worker receives versioned `notification.created` messages and loads the notification by ID. It atomically claims a notification in PostgreSQL by moving it to `PROCESSING`, incrementing `attempt_count`, and assigning a delivery lock token plus lease expiry. A second worker cannot claim the same notification while the lease is active. An expired lease is reclaimable after a worker crash.

Provider calls occur outside the claim transaction. The worker then persists one of:
- `SENT`: provider accepted the request; persist provider reference and `sent_at`.
- `RETRY_SCHEDULED`: transient provider failure; persist next attempt time and sanitized failure metadata.
- `FAILED`: permanent provider failure; persist stable error code and sanitized detail.

SQS messages are deleted after a durable terminal outcome (`SENT`/`FAILED`) or when the notification is already terminal. For `RETRY_SCHEDULED`, the message visibility is extended until the persisted next-attempt time; a later roadmap phase adds a database-driven retry scheduler and DLQ redrive. A message whose notification is currently leased is not acknowledged; its visibility is extended so the active worker can finish. Invalid/missing references are left for the queue's redrive policy.

## Provider contract

Providers implement `NotificationProvider` and receive a stable idempotency key derived from notification identity. Provider exceptions are classified as transient or permanent. The included fake provider persists acceptance in `provider_delivery` with a unique provider/idempotency key, allowing repeat calls to return the same provider reference across worker restarts.

No real email/SMS provider is selected in this phase. A real adapter requires an explicit provider decision and credentials/configuration. The interface documents the provider idempotency capability; not every real provider supports it.

## Delivery guarantee and ambiguity

The worker is at-least-once. If a real provider accepts a send and the worker crashes before persisting `SENT`, the message may be retried. A provider that honors the supplied idempotency key can suppress duplicate logical sends. Without provider-side idempotency, exactly-once external delivery cannot be guaranteed; the ambiguity is operationally documented and must be handled through provider reconciliation where available.

## Concurrency and shutdown

The poller requests no more messages than available worker permits, uses a bounded executor, and long-polls SQS. On shutdown it stops polling and waits for in-flight tasks for a bounded interval. Unacknowledged work becomes visible again after its SQS visibility timeout.

## Configuration

The worker is disabled by default. Configure queue URL, region, concurrency, long-poll duration and visibility timeout before enabling it. AWS credentials use the SDK default provider chain. The included LocalStack end-to-end test covers API -> PostgreSQL/outbox -> SQS -> worker -> fake provider -> final notification state.
