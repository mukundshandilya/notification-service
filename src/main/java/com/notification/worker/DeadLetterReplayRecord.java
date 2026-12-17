package com.notification.worker;

import java.util.UUID;

public record DeadLetterReplayRecord(UUID id, Long notificationId, String rawPayload, UUID lockToken) {
}
