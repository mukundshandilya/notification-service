package com.notification.mapper;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.model.Notification;
import com.notification.model.NotificationChannel;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

public class NotificationMapper {

    public static NotificationResponse toNotificationResponseDTO(Notification notification) {
        NotificationResponse response = new NotificationResponse();
        response.setId(notification.getId());
        response.setStatus(notification.getStatus());
        response.setChannel(notification.getChannel());
        response.setCreatedAt(notification.getCreatedAt());
        response.setUpdatedAt(notification.getUpdatedAt());
        response.setSentAt(notification.getSentAt());
        response.setAttemptCount(notification.getAttemptCount());
        return response;
    }

    public static Notification toNotificationModel(NotificationRequest request, Clock clock, UUID tenantId) {
        Instant now = clock.instant();
        NotificationChannel channel = request.getChannel() == null
                ? NotificationChannel.EMAIL : request.getChannel();
        return new Notification(request.getRecipient().trim(), request.getMessage(), channel, tenantId, now, now);
    }
}
