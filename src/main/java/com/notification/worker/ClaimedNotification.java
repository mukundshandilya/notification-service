package com.notification.worker;

import com.notification.model.NotificationChannel;

import java.util.UUID;

public record ClaimedNotification(
        Long id,
        String recipient,
        String message,
        NotificationChannel channel,
        int attemptCount,
        UUID lockToken) {
}
