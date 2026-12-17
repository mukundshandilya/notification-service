package com.notification.service;

import com.notification.exception.DailyQuotaExceededException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

@Service
public class TenantQuotaService {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public TenantQuotaService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional
    public void reserveDailyNotification(UUID tenantId) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        Integer count = jdbcTemplate.query("""
                INSERT INTO tenant_usage_daily (tenant_id, usage_date, notification_count)
                SELECT id, ?, 1
                FROM tenant
                WHERE id = ? AND status = 'ACTIVE'
                ON CONFLICT (tenant_id, usage_date)
                DO UPDATE SET notification_count = tenant_usage_daily.notification_count + 1
                WHERE tenant_usage_daily.notification_count < (
                    SELECT daily_notification_quota FROM tenant WHERE id = EXCLUDED.tenant_id
                )
                RETURNING notification_count
                """,
                resultSet -> resultSet.next() ? resultSet.getInt(1) : null,
                today,
                tenantId);
        if (count == null) {
            long secondsUntilUtcReset = 86_400 - (clock.instant().getEpochSecond() % 86_400);
            throw new DailyQuotaExceededException(secondsUntilUtcReset);
        }
    }
}
