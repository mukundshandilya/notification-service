package com.notification.mapper;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.model.Notification;
import com.notification.model.NotificationStatus;

import java.time.Clock;
import java.time.LocalDateTime;

public class NotificationMapper {

    public static NotificationResponse toNotificationResponseDTO(Notification notification) {
        NotificationResponse response = new NotificationResponse();
        response.setId(notification.getId());
        response.setMessage(notification.getMessage());
        response.setRecipient(notification.getRecipient());
        response.setStatus(notification.getStatus());
        response.setCreatedAt(notification.getCreatedAt());
        return response;
    }

    public static Notification toNotificationModel(NotificationRequest request, Clock clock) {
        LocalDateTime now = LocalDateTime.now(clock);

        Notification notification = new Notification();
        notification.setRecipient(request.getRecipient());
        notification.setMessage(request.getMessage());
        notification.setCreatedAt(now);
        notification.setUpdatedAt(now);
        notification.setStatus(NotificationStatus.PENDING);
        return notification;
    }
}
