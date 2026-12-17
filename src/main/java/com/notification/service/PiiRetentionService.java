package com.notification.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;

@Service
public class PiiRetentionService {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final int terminalPayloadRetentionDays;
    private final int replayedDeadLetterPayloadRetentionDays;

    public PiiRetentionService(
            JdbcTemplate jdbcTemplate,
            Clock clock,
            @Value("${notification.retention.terminal-payload-days:30}") int terminalPayloadRetentionDays,
            @Value("${notification.retention.dead-letter-payload-days:14}") int replayedDeadLetterPayloadRetentionDays) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.terminalPayloadRetentionDays = Math.max(1, terminalPayloadRetentionDays);
        this.replayedDeadLetterPayloadRetentionDays = Math.max(1, replayedDeadLetterPayloadRetentionDays);
    }

    @Transactional
    public RetentionResult purgeExpiredPayloads() {
        Instant now = clock.instant();
        Instant notificationCutoff = now.minusSeconds(terminalPayloadRetentionDays * 86_400L);
        Instant deadLetterCutoff = now.minusSeconds(replayedDeadLetterPayloadRetentionDays * 86_400L);

        int notificationsRedacted = jdbcTemplate.update("""
                UPDATE notification
                SET recipient = NULL,
                    message = NULL,
                    payload_purged_at = ?
                WHERE payload_purged_at IS NULL
                  AND status IN ('SENT', 'FAILED')
                  AND created_at < ?
                """, Timestamp.from(now), Timestamp.from(notificationCutoff));

        int deadLetterPayloadsPurged = jdbcTemplate.update("""
                UPDATE dead_letter_record
                SET raw_payload = NULL,
                    payload_purged_at = ?
                WHERE raw_payload IS NOT NULL
                  AND status = 'REPLAYED'
                  AND created_at < ?
                """, Timestamp.from(now), Timestamp.from(deadLetterCutoff));

        int rateLimitBucketsDeleted = jdbcTemplate.update("""
                DELETE FROM tenant_rate_limit_bucket
                WHERE window_start < ?
                """, Timestamp.from(now.minusSeconds(2 * 86_400L)));

        int usageBucketsDeleted = jdbcTemplate.update("""
                DELETE FROM tenant_usage_daily
                WHERE usage_date < ?
                """, java.sql.Date.valueOf(now.atZone(java.time.ZoneOffset.UTC).toLocalDate().minusDays(400)));

        return new RetentionResult(
                notificationsRedacted,
                deadLetterPayloadsPurged,
                rateLimitBucketsDeleted,
                usageBucketsDeleted);
    }

    public record RetentionResult(
            int notificationsRedacted,
            int deadLetterPayloadsPurged,
            int rateLimitBucketsDeleted,
            int usageBucketsDeleted) {
    }
}
