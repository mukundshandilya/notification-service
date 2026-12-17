package com.notification.service;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.exception.NotificationInsertException;
import com.notification.exception.NotificationNotFoundException;
import com.notification.mapper.NotificationMapper;
import com.notification.model.Notification;
import com.notification.model.NotificationStatus;
import com.notification.repository.NotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationRepository repository;
    private final Clock clock;

    public NotificationService(NotificationRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public NotificationResponse createNotification(NotificationRequest request) {
        Notification persisted;

        try {
            log.info("Initiating notification persistence");
            persisted = repository.save(NotificationMapper.toNotificationModel(request, clock));
            log.info("Notification persisted successfully, id={}", persisted.getId());
        } catch (Exception exception) {
            log.error("Failed to persist notification", exception);
            throw new NotificationInsertException("Notification insertion failed");
        }

        return NotificationMapper.toNotificationResponseDTO(persisted);
    }

    public NotificationResponse getNotification(Long id) {
        log.info("Fetching notification id={}", id);

        Optional<Notification> optionalEntity = repository.findById(id);
        if (optionalEntity.isEmpty()) {
            throw new NotificationNotFoundException("Notification not found");
        }

        return NotificationMapper.toNotificationResponseDTO(optionalEntity.get());
    }

    public List<NotificationResponse> getNotificationByStatus(NotificationStatus status) {
        log.info("Fetching notifications by status={}", status);

        List<Notification> notifications = repository.findByStatus(status);
        if (notifications.isEmpty()) {
            return Collections.emptyList();
        }

        List<NotificationResponse> responses = new ArrayList<>();
        for (Notification notification : notifications) {
            responses.add(NotificationMapper.toNotificationResponseDTO(notification));
        }

        log.info("Fetched {} notifications with status={}", responses.size(), status);
        return responses;
    }
}
