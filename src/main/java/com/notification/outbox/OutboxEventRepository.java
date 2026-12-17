package com.notification.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.model.Notification;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class OutboxEventRepository {

    private static final String REQUEST_ID_MDC_KEY = "requestId";
    private static final String TRACEPARENT_MDC_KEY = "traceparent";

    private static final String CLAIM_BATCH_SQL = """
            WITH claimable AS (
                SELECT event_id
                FROM outbox_event
                WHERE (status = 'PENDING' AND available_at <= ?)
                   OR (status = 'IN_PROGRESS' AND locked_until <= ?)
                ORDER BY created_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED
            )
            UPDATE outbox_event AS event
            SET status = 'IN_PROGRESS',
                attempt_count = event.attempt_count + 1,
                locked_until = ?,
                lock_token = ?
            FROM claimable
            WHERE event.event_id = claimable.event_id
            RETURNING event.event_id,
                      event.event_type,
                      event.payload::text AS payload,
                      event.correlation_id,
                      event.attempt_count,
                      event.lock_token
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OutboxEventRepository(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public void enqueueNotificationCreated(Notification notification) {
        Instant now = clock.instant();
        UUID eventId = UUID.randomUUID();
        String correlationId = MDC.get(REQUEST_ID_MDC_KEY);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }
        String traceparent = MDC.get(TRACEPARENT_MDC_KEY);

        NotificationCreatedEvent event = new NotificationCreatedEvent(
                eventId,
                "notification.created",
                1,
                notification.getId(),
                correlationId,
                traceparent,
                now);

        final String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize notification outbox event", exception);
        }

        jdbcTemplate.update("""
                INSERT INTO outbox_event (
                    event_id, aggregate_type, notification_id, tenant_id, event_type, schema_version,
                    payload, correlation_id, traceparent, status, attempt_count,
                    available_at, created_at
                )
                VALUES (?, 'Notification', ?, ?, 'notification.created', 1,
                        ?::jsonb, ?, ?, 'PENDING', 0, ?, ?)
                """,
                eventId,
                notification.getId(),
                notification.getTenantId(),
                payload,
                correlationId,
                traceparent,
                Timestamp.from(now),
                Timestamp.from(now));
    }

    @Transactional
    public List<ClaimedOutboxEvent> claimBatch(int batchSize, Instant now, Duration leaseDuration) {
        UUID lockToken = UUID.randomUUID();
        Instant leaseUntil = now.plus(leaseDuration);
        return jdbcTemplate.query(
                CLAIM_BATCH_SQL,
                (resultSet, rowNumber) -> new ClaimedOutboxEvent(
                        resultSet.getObject("event_id", UUID.class),
                        resultSet.getString("event_type"),
                        resultSet.getString("payload"),
                        resultSet.getString("correlation_id"),
                        resultSet.getInt("attempt_count"),
                        resultSet.getObject("lock_token", UUID.class)),
                Timestamp.from(now),
                Timestamp.from(now),
                batchSize,
                Timestamp.from(leaseUntil),
                lockToken);
    }


    @Transactional
    public int enqueueDueRetries(Instant now, int batchSize) {
        return jdbcTemplate.update("""
                WITH due AS (
                    SELECT n.id AS notification_id,
                           n.tenant_id,
                           n.attempt_count AS event_sequence,
                           COALESCE(latest.correlation_id, gen_random_uuid()::text) AS correlation_id,
                           latest.traceparent
                    FROM notification n
                    LEFT JOIN LATERAL (
                        SELECT event.correlation_id, event.traceparent
                        FROM outbox_event event
                        WHERE event.notification_id = n.id
                        ORDER BY event.created_at DESC
                        LIMIT 1
                    ) latest ON TRUE
                    WHERE n.status = 'RETRY_SCHEDULED'
                      AND n.next_attempt_at <= ?
                      AND NOT EXISTS (
                          SELECT 1
                          FROM outbox_event existing
                          WHERE existing.notification_id = n.id
                            AND existing.event_type = 'notification.retry_scheduled'
                            AND existing.event_sequence = n.attempt_count
                      )
                    ORDER BY n.next_attempt_at
                    LIMIT ?
                    FOR UPDATE OF n SKIP LOCKED
                ),
                event_rows AS (
                    SELECT gen_random_uuid() AS event_id, due.*
                    FROM due
                )
                INSERT INTO outbox_event (
                    event_id, aggregate_type, notification_id, tenant_id, event_type, event_sequence,
                    schema_version, payload, correlation_id, traceparent, status,
                    attempt_count, available_at, created_at
                )
                SELECT event_rows.event_id,
                       'Notification',
                       event_rows.notification_id,
                       event_rows.tenant_id,
                       'notification.retry_scheduled',
                       event_rows.event_sequence,
                       1,
                       jsonb_build_object(
                           'eventId', event_rows.event_id,
                           'eventType', 'notification.retry_scheduled',
                           'schemaVersion', 1,
                           'notificationId', event_rows.notification_id,
                           'correlationId', event_rows.correlation_id,
                           'traceparent', event_rows.traceparent,
                           'occurredAt', ?::timestamptz
                       ),
                       event_rows.correlation_id,
                       event_rows.traceparent,
                       'PENDING',
                       0,
                       ?,
                       ?
                FROM event_rows
                ON CONFLICT (notification_id, event_type, event_sequence) DO NOTHING
                """,
                Timestamp.from(now),
                Math.max(1, batchSize),
                Timestamp.from(now),
                Timestamp.from(now),
                Timestamp.from(now));
    }

    public void enqueueDeadLetterEvent(
            Long notificationId,
            int attemptCount,
            String failureCode,
            String safeFailureDetail) {
        Instant now = clock.instant();
        UUID eventId = UUID.randomUUID();
        String correlationId = MDC.get(REQUEST_ID_MDC_KEY);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }
        String traceparent = MDC.get(TRACEPARENT_MDC_KEY);
        DeadLetterEvent event = new DeadLetterEvent(
                eventId,
                "notification.dead_lettered",
                1,
                notificationId,
                correlationId,
                traceparent,
                failureCode,
                safeFailureDetail,
                now);

        final String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize notification dead-letter event", exception);
        }

        jdbcTemplate.update("""
                INSERT INTO outbox_event (
                    event_id, aggregate_type, notification_id, tenant_id, event_type, event_sequence,
                    schema_version, payload, correlation_id, traceparent, status,
                    attempt_count, available_at, created_at
                )
                SELECT ?, 'Notification', ?, notification.tenant_id, 'notification.dead_lettered', ?,
                       1, ?::jsonb, ?, ?, 'PENDING', 0, ?, ?
                FROM notification
                WHERE notification.id = ?
                """,
                eventId,
                notificationId,
                Math.max(1, attemptCount),
                payload,
                correlationId,
                traceparent,
                Timestamp.from(now),
                Timestamp.from(now),
                notificationId);
    }

    public boolean markPublished(UUID eventId, UUID lockToken, Instant publishedAt) {
        int updated = jdbcTemplate.update("""
                UPDATE outbox_event
                SET status = 'PUBLISHED',
                    published_at = ?,
                    locked_until = NULL,
                    lock_token = NULL,
                    last_error_code = NULL,
                    last_error_detail = NULL
                WHERE event_id = ? AND status = 'IN_PROGRESS' AND lock_token = ?
                """, Timestamp.from(publishedAt), eventId, lockToken);
        return updated == 1;
    }

    public boolean markRetryable(
            UUID eventId,
            UUID lockToken,
            Instant availableAt,
            String errorCode,
            String safeErrorDetail) {
        int updated = jdbcTemplate.update("""
                UPDATE outbox_event
                SET status = 'PENDING',
                    available_at = ?,
                    locked_until = NULL,
                    lock_token = NULL,
                    last_error_code = ?,
                    last_error_detail = ?
                WHERE event_id = ? AND status = 'IN_PROGRESS' AND lock_token = ?
                """,
                Timestamp.from(availableAt),
                errorCode,
                safeErrorDetail,
                eventId,
                lockToken);
        return updated == 1;
    }
}
