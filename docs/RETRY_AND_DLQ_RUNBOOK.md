# Retry and dead-letter operations runbook

## Delivery and retry ownership

The service uses two separate recovery mechanisms:

1. **Provider delivery retries are database-driven.** A transient provider error moves the notification to `RETRY_SCHEDULED` with a persisted `next_attempt_at`. The retry scheduler creates a versioned `notification.retry_scheduled` outbox event when that time is due. The outbox publisher sends it to the main notification queue. This is the only retry loop for provider errors.
2. **SQS redrive handles poison messages and worker failures.** The CloudFormation queue template configures a main queue redrive policy with `maxReceiveCount: 5` and a separate DLQ. This protects against malformed events, unsupported schemas, and failures that prevent durable acknowledgement. Do not add a second application-level retry loop for the same provider failure.

Default provider retry settings:

| Setting | Default |
|---|---:|
| `MAX_RETRY_ATTEMPTS` | 3 |
| `RETRY_BASE_DELAY_MS` | 1,000 ms |
| `RETRY_MAX_DELAY_MS` | 30,000 ms |
| `RETRY_JITTER_ENABLED` | true |
| `RETRY_SCHEDULER_DELAY_MS` | 1,000 ms |
| `RETRY_SCHEDULER_BATCH_SIZE` | 100 |
| Main SQS `maxReceiveCount` | 5 |
| Main SQS visibility timeout | 120 seconds |

The retry policy uses capped exponential backoff with bounded jitter. Permanent provider errors move directly to `FAILED`. Exhausted transient attempts move to `DEAD_LETTERED` and create a durable dead-letter outbox event. The outbox publisher routes that event to the configured DLQ URL.

## Required runtime configuration

Configure the following only in an environment with the corresponding queues and least-privilege AWS permissions:

- `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`
- `AWS_REGION`
- `SQS_QUEUE_URL` — main notification queue
- `SQS_DLQ_QUEUE_URL` — dead-letter queue
- `OUTBOX_PUBLISHER_ENABLED=true`
- `NOTIFICATION_WORKER_ENABLED=true`
- `NOTIFICATION_DLQ_CAPTURE_ENABLED=true`

The publisher, worker and DLQ capture worker are disabled by default. The queue resources in `infra/cloudformation/notification-queues.yaml` are infrastructure source; their presence in the repository does not mean an AWS stack has been deployed.

## Diagnose a dead-letter record

Start with the durable record and its audit history:

```sql
SELECT id, sqs_message_id, event_id, notification_id, receive_count,
       correlation_id, failure_code, payload_hash, status, created_at,
       last_received_at, resolved_at
FROM dead_letter_record
ORDER BY created_at DESC;

SELECT dead_letter_id, action, operator_id, ticket_reference,
       target_queue_url, result, failure_code, created_at, completed_at
FROM dead_letter_audit
WHERE dead_letter_id = '<dead-letter-record-uuid>'
ORDER BY created_at;
```

Use the notification ID and correlation ID to inspect application logs. Do not copy raw payloads into tickets or chat; they are retained for controlled recovery and may contain data that should remain restricted.

Before replaying:
- Identify and fix the cause (provider outage, unsupported event schema, invalid payload, IAM/queue configuration, or worker defect).
- Confirm the notification is still in `DEAD_LETTERED`; replay refuses to reopen a terminal `SENT`/`FAILED` notification or a notification already being processed.
- Confirm the target queue URL is the main notification queue, not the DLQ.
- Use a unique operator identity and an incident/change ticket reference.

## Controlled replay

Replay is an explicit, one-record administrative operation. It runs as a non-web `dlq-admin` Spring profile; it does not expose a public replay endpoint.

PowerShell:

```powershell
$env:SPRING_PROFILES_ACTIVE = "dlq-admin"
$env:DLQ_REPLAY_ENABLED = "true"
$env:DLQ_REPLAY_ID = "<dead-letter-record-uuid>"
$env:DLQ_REPLAY_OPERATOR = "<operator-id>"
$env:DLQ_REPLAY_TICKET = "<incident-or-change-ticket>"
$env:SQS_QUEUE_URL = "<main-notification-queue-url>"
./mvnw spring-boot:run
```

Bash:

```bash
export SPRING_PROFILES_ACTIVE=dlq-admin
export DLQ_REPLAY_ENABLED=true
export DLQ_REPLAY_ID="<dead-letter-record-uuid>"
export DLQ_REPLAY_OPERATOR="<operator-id>"
export DLQ_REPLAY_TICKET="<incident-or-change-ticket>"
export SQS_QUEUE_URL="<main-notification-queue-url>"
./mvnw spring-boot:run
```

The process claims the dead-letter record with a time-bounded database lease, records an audit row, and sends the original event to the main queue. For a `notification.dead_lettered` event created by exhausted provider retries, it creates a fresh `notification.retry_scheduled` event and resets the associated notification to `PENDING` before publishing. If the send fails, the notification is restored to `DEAD_LETTERED` when it has not already been claimed by a worker, and the audit result is marked failed. Review the audit row after every attempt.

Malformed JSON is replayed unchanged only after the consumer defect is corrected. Replay is not a substitute for fixing an invalid event contract.

## Operational cautions

- SQS and provider delivery are at-least-once. Do not promise exactly-once external delivery.
- A network failure after SQS accepted a replay but before the client received confirmation is ambiguous. Database claims and provider idempotency reduce duplicate effects; inspect notification state and audit history before retrying an ambiguous operation.
- Never replay a whole queue or bulk-replay records without a separately reviewed, audited procedure.
- Never put AWS credentials or database passwords in source control or command history. Prefer the AWS SDK credential chain / IAM role and a secret manager.
- Monitor outbox age, retry-scheduled age, DLQ depth, dead-letter capture failures, replay outcomes and provider error rates.
