package com.notification.outbox;

import java.time.Instant;
import java.util.UUID;

public record NotificationCreatedEvent(
        UUID eventId,
        String eventType,
        int schemaVersion,
        Long notificationId,
        String correlationId,
        String traceparent,
        Instant occurredAt) {
}
