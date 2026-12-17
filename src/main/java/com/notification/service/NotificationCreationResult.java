package com.notification.service;

import com.notification.dto.NotificationResponse;

public record NotificationCreationResult(
        NotificationResponse response,
        boolean replayed,
        boolean idempotencyApplied) {
}
