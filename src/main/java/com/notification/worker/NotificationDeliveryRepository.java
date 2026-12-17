package com.notification.worker;

import com.notification.model.NotificationChannel;
import com.notification.model.NotificationStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class NotificationDeliveryRepository {

    private final JdbcTemplate jdbcTemplate;

    public NotificationDeliveryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public Optional<ClaimedNotification> claim(Long notificationId, Instant now, Duration leaseDuration) {
        UUID lockToken = UUID.randomUUID();
        List<ClaimedNotification> claims = jdbcTemplate.query("""
                UPDATE notification
                SET status = 'PROCESSING',
                    attempt_count = attempt_count + 1,
                    updated_at = ?,
                    delivery_lease_until = ?,
                    delivery_lock_token = ?
                WHERE id = ?
                  AND (
                        status IN ('PENDING', 'QUEUED')
                        OR (status = 'RETRY_SCHEDULED'
                            AND (next_attempt_at IS NULL OR next_attempt_at <= ?))
                        OR (status = 'PROCESSING'
                            AND (delivery_lease_until IS NULL OR delivery_lease_until <= ?))
                  )
                RETURNING id, recipient, message, channel, attempt_count, delivery_lock_token
                """,
                (resultSet, rowNumber) -> new ClaimedNotification(
                        resultSet.getLong("id"),
                        resultSet.getString("recipient"),
                        resultSet.getString("message"),
                        NotificationChannel.valueOf(resultSet.getString("channel")),
                        resultSet.getInt("attempt_count"),
                        resultSet.getObject("delivery_lock_token", UUID.class)),
                Timestamp.from(now),
                Timestamp.from(now.plus(leaseDuration)),
                lockToken,
                notificationId,
                Timestamp.from(now),
                Timestamp.from(now));

        return claims.stream().findFirst();
    }

    public Optional<NotificationProcessingState> findState(Long notificationId) {
        List<NotificationProcessingState> states = jdbcTemplate.query("""
                SELECT status, next_attempt_at, delivery_lease_until
                FROM notification
                WHERE id = ?
                """,
                (resultSet, rowNumber) -> new NotificationProcessingState(
                        NotificationStatus.valueOf(resultSet.getString("status")),
                        toInstant(resultSet.getTimestamp("next_attempt_at")),
                        toInstant(resultSet.getTimestamp("delivery_lease_until"))),
                notificationId);
        return states.stream().findFirst();
    }

    public boolean markSent(
            Long notificationId,
            UUID lockToken,
            String providerMessageId,
            Instant sentAt) {
        int updated = jdbcTemplate.update("""
                UPDATE notification
                SET status = 'SENT',
                    sent_at = ?,
                    updated_at = ?,
                    provider_message_id = ?,
                    next_attempt_at = NULL,
                    last_error_code = NULL,
                    last_error_detail = NULL,
                    delivery_lease_until = NULL,
                    delivery_lock_token = NULL
                WHERE id = ? AND status = 'PROCESSING' AND delivery_lock_token = ?
                """,
                Timestamp.from(sentAt),
                Timestamp.from(sentAt),
                providerMessageId,
                notificationId,
                lockToken);
        return updated == 1;
    }

    public boolean markRetryScheduled(
            Long notificationId,
            UUID lockToken,
            Instant nextAttemptAt,
            String errorCode,
            String safeErrorDetail,
            Instant updatedAt) {
        int updated = jdbcTemplate.update("""
                UPDATE notification
                SET status = 'RETRY_SCHEDULED',
                    next_attempt_at = ?,
                    updated_at = ?,
                    last_error_code = ?,
                    last_error_detail = ?,
                    delivery_lease_until = NULL,
                    delivery_lock_token = NULL
                WHERE id = ? AND status = 'PROCESSING' AND delivery_lock_token = ?
                """,
                Timestamp.from(nextAttemptAt),
                Timestamp.from(updatedAt),
                truncate(errorCode, 100),
                truncate(safeErrorDetail, 1000),
                notificationId,
                lockToken);
        return updated == 1;
    }

    public boolean markFailed(
            Long notificationId,
            UUID lockToken,
            String errorCode,
            String safeErrorDetail,
            Instant updatedAt) {
        int updated = jdbcTemplate.update("""
                UPDATE notification
                SET status = 'FAILED',
                    next_attempt_at = NULL,
                    updated_at = ?,
                    last_error_code = ?,
                    last_error_detail = ?,
                    delivery_lease_until = NULL,
                    delivery_lock_token = NULL
                WHERE id = ? AND status = 'PROCESSING' AND delivery_lock_token = ?
                """,
                Timestamp.from(updatedAt),
                truncate(errorCode, 100),
                truncate(safeErrorDetail, 1000),
                notificationId,
                lockToken);
        return updated == 1;
    }


    public boolean markDeadLettered(
            Long notificationId,
            UUID lockToken,
            String errorCode,
            String safeErrorDetail,
            Instant updatedAt) {
        int updated = jdbcTemplate.update("""
                UPDATE notification
                SET status = 'DEAD_LETTERED',
                    next_attempt_at = NULL,
                    updated_at = ?,
                    last_error_code = ?,
                    last_error_detail = ?,
                    delivery_lease_until = NULL,
                    delivery_lock_token = NULL
                WHERE id = ? AND status = 'PROCESSING' AND delivery_lock_token = ?
                """,
                Timestamp.from(updatedAt),
                truncate(errorCode, 100),
                truncate(safeErrorDetail, 1000),
                notificationId,
                lockToken);
        return updated == 1;
    }


    public boolean markDeadLetteredFromQueue(
            Long notificationId,
            String failureCode,
            String safeFailureDetail,
            Instant updatedAt) {
        int updated = jdbcTemplate.update("""
                UPDATE notification
                SET status = 'DEAD_LETTERED',
                    next_attempt_at = NULL,
                    updated_at = ?,
                    last_error_code = ?,
                    last_error_detail = ?,
                    delivery_lease_until = NULL,
                    delivery_lock_token = NULL
                WHERE id = ?
                  AND status NOT IN ('SENT', 'FAILED', 'DEAD_LETTERED')
                """,
                Timestamp.from(updatedAt),
                truncate(failureCode, 100),
                truncate(safeFailureDetail, 1000),
                notificationId);
        return updated == 1;
    }


    public boolean resetDeadLetteredForReplay(Long notificationId, Instant updatedAt) {
        int updated = jdbcTemplate.update("""
                UPDATE notification
                SET status = 'PENDING',
                    attempt_count = 0,
                    next_attempt_at = NULL,
                    updated_at = ?,
                    last_error_code = NULL,
                    last_error_detail = NULL,
                    delivery_lease_until = NULL,
                    delivery_lock_token = NULL
                WHERE id = ? AND status IN ('DEAD_LETTERED', 'PENDING')
                """,
                Timestamp.from(updatedAt),
                notificationId);
        return updated == 1;
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.substring(0, Math.min(value.length(), maxLength));
    }

    private Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
