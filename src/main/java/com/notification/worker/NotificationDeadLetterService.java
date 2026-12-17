package com.notification.worker;

import com.notification.outbox.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class NotificationDeadLetterService {

    private final NotificationDeliveryRepository notificationRepository;
    private final OutboxEventRepository outboxRepository;

    public NotificationDeadLetterService(
            NotificationDeliveryRepository notificationRepository,
            OutboxEventRepository outboxRepository) {
        this.notificationRepository = notificationRepository;
        this.outboxRepository = outboxRepository;
    }

    @Transactional
    public boolean markDeadLettered(
            Long notificationId,
            java.util.UUID lockToken,
            int attemptCount,
            String failureCode,
            String safeFailureDetail,
            Instant occurredAt) {
        boolean updated = notificationRepository.markDeadLettered(
                notificationId, lockToken, failureCode, safeFailureDetail, occurredAt);
        if (!updated) {
            return false;
        }
        outboxRepository.enqueueDeadLetterEvent(
                notificationId, attemptCount, failureCode, safeFailureDetail);
        return true;
    }
}
