package com.notification.worker;

import java.util.UUID;

public record DeadLetterReplayRecord(UUID id, String rawPayload, UUID lockToken) {
}
