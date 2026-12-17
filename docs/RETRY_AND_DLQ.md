# Retry, SQS redrive and dead-letter operations

## Delivery retry policy

Transient provider failures use one retry owner: PostgreSQL plus the transactional outbox. SQS redrive is reserved for poison messages and failures that prevent the worker from durably processing an event.

| Setting | Default | Meaning |
|---|---:|---|
| Maximum provider attempts | 3 | Includes the initial attempt |
| Base delay | 1,000 ms | Delay after the first transient failure |
| Backoff | Exponential | Doubles for each subsequent retry |
| Maximum delay | 30,000 ms | Caps exponential backoff |
| Jitter | 0.5–1.5× | Reduces synchronized retry bursts |

The worker claims the notification and increments `attempt_count`. A transient failure before the limit persists `RETRY_SCHEDULED` and `next_attempt_at`; only after that database update commits does the worker acknowledge the current SQS message. The scheduled retry publisher selects due rows with `FOR UPDATE SKIP LOCKED` and creates one `notification.retry_scheduled` outbox event per notification/attempt sequence. The ordinary outbox publisher then sends that event to the main queue.

The outbox uniqueness key `(notification_id, event_type, event_sequence)` prevents repeated scheduler polls from creating duplicate retry events. Delivery remains at-least-once; database claims and provider idempotency protect duplicate events.

Permanent provider failures are persisted as `FAILED` and acknowledged without retry. Unexpected provider exceptions are classified as transient. When the configured attempt limit is exhausted, the notification is atomically marked `DEAD_LETTERED` and a `notification.dead_lettered` outbox event is created. That event is routed to the SQS DLQ.

## SQS queue and redrive policy

Deploy the standard queues from the repository template:

```bash
aws cloudformation deploy \
  --template-file infra/cloudformation/notification-queues.yaml \
  --stack-name notification-service-queues
```

The template configures:
- Main queue visibility timeout: 120 seconds (greater than the 60-second database processing lease).
- Long polling: 20 seconds.
- Main queue retention: 4 days.
- Redrive after 5 unsuccessful receives.
- DLQ retention: 14 days.
- SQS-managed server-side encryption.

The main queue redrive policy catches malformed/unsupported messages and repeated infrastructure failures that the worker cannot persist. Provider transient retries do not consume SQS receives: they are durably scheduled in PostgreSQL and the original message is acknowledged.

Configure the queue URLs from the CloudFormation outputs:

| Environment variable | Required when | Purpose |
|---|---|---|
| `SQS_QUEUE_URL` | Publisher or worker enabled | Main notification queue |
| `SQS_DLQ_QUEUE_URL` | DLQ routing/capture enabled | Dead-letter queue |
| `OUTBOX_PUBLISHER_ENABLED=true` | Always for retry dispatch | Publishes normal, retry and dead-letter outbox events |
| `NOTIFICATION_WORKER_ENABLED=true` | Worker deployment | Consumes main queue and runs retry scheduler |
| `NOTIFICATION_DLQ_CAPTURE_ENABLED=true` | DLQ operations | Persists DLQ messages and removes them only after DB commit |
| `NOTIFICATION_WORKER_CONCURRENCY=4` | Optional | Bounded main worker concurrency |
| `NOTIFICATION_WORKER_VISIBILITY_TIMEOUT_SECONDS=120` | Optional | Must remain above the database processing lease |
| `MAX_RETRY_ATTEMPTS=3` | Optional | Provider attempt limit |
| `RETRY_BASE_DELAY_MS=1000` | Optional | Initial retry delay |
| `RETRY_MAX_DELAY_MS=30000` | Optional | Maximum retry delay |
| `RETRY_JITTER_ENABLED=true` | Optional | Enable bounded jitter |

The publisher/worker use the AWS SDK default credential provider chain. Do not put AWS access keys in application properties or source control. No AWS stack has been deployed by this repository change.

## DLQ capture and durable state

The DLQ capture worker reads the SQS approximate receive count, event ID (when parseable), notification ID, correlation ID, failure category, SHA-256 payload hash and raw message body. It inserts a `dead_letter_record` and updates a linked non-terminal notification to `DEAD_LETTERED` in one database transaction. It deletes the SQS DLQ message only after that transaction succeeds.

Malformed payloads are stored without logging their contents. Keep event payloads free of recipient addresses and message bodies; the outbox event envelope should carry identifiers and correlation metadata only. Raw payload storage exists for controlled replay and should be covered by the database's encryption, access and retention policies.

## Audited manual replay

There is deliberately no public or unauthenticated HTTP replay endpoint. Replay is an opt-in non-web command in the `dlq-admin` Spring profile. It requires:
- A dead-letter record UUID.
- A named operator.
- An incident/change ticket reference.
- The target main queue URL.
- Database access and an AWS identity permitted to send to the main queue.

Example (run only from an approved admin environment):

```bash
export SPRING_PROFILES_ACTIVE=dlq-admin
export DLQ_REPLAY_ENABLED=true
export DLQ_REPLAY_ID="<dead-letter-record-uuid>"
export DLQ_REPLAY_OPERATOR="operator-id"
export DLQ_REPLAY_TICKET="INC-12345"
export SQS_QUEUE_URL="<main-queue-url>"
./mvnw spring-boot:run -Dspring-boot.run.profiles=dlq-admin
```

The replay service claims a five-minute replay lease, writes an audit row with operator/ticket/target, and records success or failure. A provider-exhaustion event is converted to a fresh `notification.retry_scheduled` event and resets the notification's attempt counter under the operator-approved replay. Other valid poison events are replayed unchanged; fix the consumer/schema/infrastructure cause first. Invalid JSON is replayed unchanged only after the parser/producer defect is corrected.

If SQS send fails, the record is reopened and the audit is marked failed. If the process crashes after SQS accepted the message but before the database audit completes, the lease eventually expires; replay may send a duplicate, which the notification claim and provider idempotency key must safely absorb. Review outstanding `REQUESTED` audit rows before retrying an expired replay.

## IAM permissions

Grant least privilege to separate runtime identities where practical:
- Outbox publisher: `sqs:SendMessage` on the main queue and DLQ.
- Main worker: `sqs:ReceiveMessage`, `sqs:DeleteMessage`, `sqs:ChangeMessageVisibility`, and `sqs:GetQueueAttributes` on the main queue.
- DLQ capture worker: `sqs:ReceiveMessage`, `sqs:DeleteMessage`, and `sqs:GetQueueAttributes` on the DLQ.
- Replay command: `sqs:SendMessage` on the main queue.

## Operational checks

Monitor main-queue visible/in-flight depth, age of oldest message, DLQ visible depth, retry-scheduler enqueue count, provider retry exhaustion count and open dead-letter records. Alert on sustained DLQ growth and on a non-zero oldest-message age beyond the service objective. Triage the durable record and audit history before replaying; never repeatedly redrive an unchanged poison payload.
