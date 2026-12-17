package com.notification.provider;

import com.notification.model.NotificationChannel;

public record NotificationDeliveryCommand(
        Long notificationId,
        NotificationChannel channel,
        String recipient,
        String message,
        String idempotencyKey,
        int attemptCount) {
}
