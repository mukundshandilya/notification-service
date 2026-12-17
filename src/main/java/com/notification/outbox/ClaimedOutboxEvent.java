package com.notification.outbox;

import java.util.UUID;

public record ClaimedOutboxEvent(
        UUID eventId,
        String eventType,
        String payload,
        String correlationId,
        int attemptCount,
        UUID lockToken) {
}
