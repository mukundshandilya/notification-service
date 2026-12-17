package com.notification.outbox;

import java.time.Instant;
import java.util.UUID;

public record DeadLetterEvent(
        UUID eventId,
        String eventType,
        int schemaVersion,
        Long notificationId,
        String correlationId,
        String traceparent,
        String failureCode,
        String failureDetail,
        Instant occurredAt) {
}
