package com.notification.worker;

import com.notification.model.NotificationStatus;

import java.time.Instant;

public record NotificationProcessingState(
        NotificationStatus status,
        Instant nextAttemptAt,
        Instant deliveryLeaseUntil) {
}
