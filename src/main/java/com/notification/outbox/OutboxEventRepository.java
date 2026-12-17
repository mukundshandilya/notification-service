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
                    event_id, aggregate_type, notification_id, event_type, schema_version,
                    payload, correlation_id, traceparent, status, attempt_count,
                    available_at, created_at
                )
                VALUES (?, 'Notification', ?, 'notification.created', 1,
                        ?::jsonb, ?, ?, 'PENDING', 0, ?, ?)
                """,
                eventId,
                notification.getId(),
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
