package com.notification.worker;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

@Service
public class DeadLetterCaptureService {

    private final DeadLetterRepository deadLetterRepository;
    private final NotificationDeliveryRepository notificationRepository;
    private final Clock clock;

    public DeadLetterCaptureService(
            DeadLetterRepository deadLetterRepository,
            NotificationDeliveryRepository notificationRepository,
            Clock clock) {
        this.deadLetterRepository = deadLetterRepository;
        this.notificationRepository = notificationRepository;
        this.clock = clock;
    }

    @Transactional
    public UUID capture(
            String sqsMessageId,
            UUID eventId,
            Long notificationId,
            int receiveCount,
            String correlationId,
            String failureCode,
            String payloadHash,
            String rawPayload) {
        var now = clock.instant();
        UUID recordId = deadLetterRepository.record(
                sqsMessageId,
                eventId,
                notificationId,
                receiveCount,
                correlationId,
                failureCode,
                payloadHash,
                rawPayload,
                now);
        if (notificationId != null && deadLetterRepository.isOpen(recordId)) {
            notificationRepository.markDeadLetteredFromQueue(
                    notificationId,
                    failureCode,
                    "Message moved to the SQS dead-letter queue after repeated receive failures",
                    now);
        }
        return recordId;
    }
}
