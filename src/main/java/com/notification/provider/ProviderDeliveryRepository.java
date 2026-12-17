package com.notification.provider;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class ProviderDeliveryRepository {

    private final JdbcTemplate jdbcTemplate;

    public ProviderDeliveryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public ProviderDeliveryResult recordAccepted(
            String providerName,
            String idempotencyKey,
            Long notificationId,
            String candidateProviderMessageId,
            Instant acceptedAt) {
        List<ProviderDeliveryResult> results = jdbcTemplate.query("""
                INSERT INTO provider_delivery (
                    id, provider_name, idempotency_key, notification_id,
                    provider_message_id, accepted_at, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (provider_name, idempotency_key)
                DO UPDATE SET provider_message_id = provider_delivery.provider_message_id
                RETURNING provider_name, provider_message_id, accepted_at
                """,
                (resultSet, rowNumber) -> new ProviderDeliveryResult(
                        resultSet.getString("provider_name"),
                        resultSet.getString("provider_message_id"),
                        resultSet.getTimestamp("accepted_at").toInstant()),
                UUID.randomUUID(),
                providerName,
                idempotencyKey,
                notificationId,
                candidateProviderMessageId,
                Timestamp.from(acceptedAt),
                Timestamp.from(acceptedAt));

        if (results.isEmpty()) {
            throw new IllegalStateException("Provider idempotency record was not persisted");
        }
        return results.get(0);
    }
}
