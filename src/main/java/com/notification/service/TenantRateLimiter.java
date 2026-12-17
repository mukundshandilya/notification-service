package com.notification.service;

import com.notification.exception.RateLimitExceededException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class TenantRateLimiter {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public TenantRateLimiter(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void consumeRequest(UUID tenantId) {
        Instant now = clock.instant();
        Instant windowStart = now.truncatedTo(ChronoUnit.MINUTES);
        Integer count = jdbcTemplate.query("""
                INSERT INTO tenant_rate_limit_bucket (tenant_id, window_start, request_count)
                SELECT id, ?, 1
                FROM tenant
                WHERE id = ? AND status = 'ACTIVE'
                ON CONFLICT (tenant_id, window_start)
                DO UPDATE SET request_count = tenant_rate_limit_bucket.request_count + 1
                WHERE tenant_rate_limit_bucket.request_count < (
                    SELECT requests_per_minute FROM tenant WHERE id = EXCLUDED.tenant_id
                )
                RETURNING request_count
                """,
                resultSet -> resultSet.next() ? resultSet.getInt(1) : null,
                Timestamp.from(windowStart),
                tenantId);
        if (count == null) {
            long retryAfter = 60 - (now.getEpochSecond() % 60);
            throw new RateLimitExceededException(retryAfter);
        }
    }
}
