package com.notification.worker;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class DeadLetterRepository {

    private final JdbcTemplate jdbcTemplate;

    public DeadLetterRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public UUID record(
            String sqsMessageId,
            UUID eventId,
            Long notificationId,
            int receiveCount,
            String correlationId,
            String failureCode,
            String payloadHash,
            String rawPayload,
            Instant now) {
        List<UUID> ids = jdbcTemplate.query("""
                INSERT INTO dead_letter_record (
                    id, sqs_message_id, event_id, notification_id, tenant_id, receive_count,
                    correlation_id, failure_code, payload_hash, raw_payload,
                    status, created_at, last_received_at
                )
                VALUES (?, ?, ?, ?, (SELECT tenant_id FROM notification WHERE id = ?),
                        ?, ?, ?, ?, ?, 'OPEN', ?, ?)
                ON CONFLICT (sqs_message_id)
                DO UPDATE SET
                    receive_count = GREATEST(dead_letter_record.receive_count, EXCLUDED.receive_count),
                    failure_code = EXCLUDED.failure_code,
                    correlation_id = COALESCE(dead_letter_record.correlation_id, EXCLUDED.correlation_id),
                    payload_hash = EXCLUDED.payload_hash,
                    raw_payload = EXCLUDED.raw_payload,
                    last_received_at = EXCLUDED.last_received_at
                RETURNING id
                """,
                (resultSet, rowNumber) -> resultSet.getObject("id", UUID.class),
                UUID.randomUUID(),
                sqsMessageId,
                eventId,
                notificationId,
                notificationId,
                Math.max(1, receiveCount),
                correlationId,
                truncate(failureCode, 100),
                payloadHash,
                rawPayload,
                Timestamp.from(now),
                Timestamp.from(now));
        if (ids.isEmpty()) {
            throw new IllegalStateException("Dead-letter record was not persisted");
        }
        return ids.get(0);
    }

    public DeadLetterReplayRecord claimForReplay(UUID deadLetterId, Instant now, java.time.Duration lease) {
        UUID lockToken = UUID.randomUUID();
        List<DeadLetterReplayRecord> records = jdbcTemplate.query("""
                UPDATE dead_letter_record
                SET status = 'REPLAYING',
                    replay_lock_token = ?,
                    replay_lease_until = ?
                WHERE id = ?
                  AND (status = 'OPEN'
                       OR (status = 'REPLAYING' AND replay_lease_until <= ?))
                RETURNING id, notification_id, raw_payload, replay_lock_token
                """,
                (resultSet, rowNumber) -> new DeadLetterReplayRecord(
                        resultSet.getObject("id", UUID.class),
                        resultSet.getObject("notification_id", Long.class),
                        resultSet.getString("raw_payload"),
                        resultSet.getObject("replay_lock_token", UUID.class)),
                lockToken,
                Timestamp.from(now.plus(lease)),
                deadLetterId,
                Timestamp.from(now));
        return records.stream().findFirst().orElse(null);
    }

    public UUID createReplayAudit(
            UUID deadLetterId,
            String operatorId,
            String ticketReference,
            String targetQueueUrl,
            Instant now) {
        UUID auditId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO dead_letter_audit (
                    id, dead_letter_id, action, operator_id, ticket_reference,
                    target_queue_url, result, created_at
                )
                VALUES (?, ?, 'REPLAY', ?, ?, ?, 'REQUESTED', ?)
                """,
                auditId,
                deadLetterId,
                truncate(operatorId, 128),
                truncate(ticketReference, 128),
                truncate(targetQueueUrl, 1024),
                Timestamp.from(now));
        return auditId;
    }

    @Transactional
    public boolean completeReplay(UUID deadLetterId, UUID lockToken, UUID auditId, Instant now) {
        int recordUpdated = jdbcTemplate.update("""
                UPDATE dead_letter_record
                SET status = 'REPLAYED', resolved_at = ?,
                    replay_lock_token = NULL, replay_lease_until = NULL
                WHERE id = ? AND status = 'REPLAYING' AND replay_lock_token = ?
                """, Timestamp.from(now), deadLetterId, lockToken);
        if (recordUpdated != 1) {
            return false;
        }
        jdbcTemplate.update("""
                UPDATE dead_letter_audit
                SET result = 'SUCCESS', completed_at = ?
                WHERE id = ? AND result = 'REQUESTED'
                """, Timestamp.from(now), auditId);
        return true;
    }

    @Transactional
    public void failReplay(UUID deadLetterId, UUID lockToken, UUID auditId, String failureCode, Instant now) {
        jdbcTemplate.update("""
                UPDATE dead_letter_record
                SET status = 'OPEN', replay_lock_token = NULL, replay_lease_until = NULL
                WHERE id = ? AND status = 'REPLAYING' AND replay_lock_token = ?
                """, deadLetterId, lockToken);
        jdbcTemplate.update("""
                UPDATE dead_letter_audit
                SET result = 'FAILED', failure_code = ?, completed_at = ?
                WHERE id = ? AND result = 'REQUESTED'
                """, truncate(failureCode, 100), Timestamp.from(now), auditId);
    }


    public boolean isReplayed(UUID deadLetterId) {
        Boolean replayed = jdbcTemplate.queryForObject(
                "SELECT status = 'REPLAYED' FROM dead_letter_record WHERE id = ?",
                Boolean.class,
                deadLetterId);
        return Boolean.TRUE.equals(replayed);
    }

    public boolean isOpen(UUID deadLetterId) {
        Boolean open = jdbcTemplate.queryForObject(
                "SELECT status = 'OPEN' FROM dead_letter_record WHERE id = ?",
                Boolean.class,
                deadLetterId);
        return Boolean.TRUE.equals(open);
    }

    public boolean resetDeadLetteredForReplay(Long notificationId, Instant updatedAt) {
        if (notificationId == null) {
            return true;
        }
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
                """, Timestamp.from(updatedAt), notificationId);
        return updated == 1;
    }

    public void restoreDeadLetteredAfterReplayFailure(Long notificationId, Instant updatedAt) {
        if (notificationId == null) {
            return;
        }
        jdbcTemplate.update("""
                UPDATE notification
                SET status = 'DEAD_LETTERED',
                    updated_at = ?,
                    last_error_code = 'DLQ_REPLAY_FAILED',
                    last_error_detail = 'Dead-letter replay did not complete; inspect replay audit'
                WHERE id = ? AND status = 'PENDING'
                """, Timestamp.from(updatedAt), notificationId);
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.substring(0, Math.min(value.length(), maxLength));
    }
}
