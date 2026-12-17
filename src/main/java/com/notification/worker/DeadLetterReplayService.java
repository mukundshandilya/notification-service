package com.notification.worker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.outbox.DeadLetterEvent;
import com.notification.outbox.NotificationCreatedEvent;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

@Service
public class DeadLetterReplayService {

    private final DeadLetterRepository repository;
    private final NotificationDeliveryRepository notificationRepository;
    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public DeadLetterReplayService(
            DeadLetterRepository repository,
            NotificationDeliveryRepository notificationRepository,
            SqsClient sqsClient,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = repository;
        this.notificationRepository = notificationRepository;
        this.sqsClient = sqsClient;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public void replay(
            UUID deadLetterId,
            String operatorId,
            String ticketReference,
            String targetQueueUrl) {
        requireValue(operatorId, "operatorId");
        requireValue(ticketReference, "ticketReference");
        requireValue(targetQueueUrl, "targetQueueUrl");
        if (operatorId.length() > 128 || ticketReference.length() > 128) {
            throw new IllegalArgumentException("Operator and ticket reference must be at most 128 characters");
        }

        var claimed = repository.claimForReplay(deadLetterId, clock.instant(), Duration.ofMinutes(5));
        if (claimed == null) {
            throw new IllegalStateException("Dead-letter record is not open or is already being replayed");
        }

        UUID auditId = repository.createReplayAudit(
                deadLetterId, operatorId, ticketReference, targetQueueUrl, clock.instant());
        boolean notificationReset = false;
        try {
            if (claimed.notificationId() != null) {
                notificationReset = notificationRepository.resetDeadLetteredForReplay(
                        claimed.notificationId(), clock.instant());
                if (!notificationReset) {
                    throw new IllegalStateException(
                            "Notification is not dead-lettered; refusing to replay a terminal or active delivery");
                }
            }
            String replayPayload = prepareReplayPayload(claimed.rawPayload());
            sqsClient.sendMessage(SendMessageRequest.builder()
                    .queueUrl(targetQueueUrl)
                    .messageBody(replayPayload)
                    .build());
            if (!repository.completeReplay(deadLetterId, claimed.lockToken(), auditId, clock.instant())) {
                throw new IllegalStateException("Dead-letter replay lease was lost after SQS accepted the message");
            }
        } catch (RuntimeException exception) {
            if (notificationReset) {
                repository.restoreDeadLetteredAfterReplayFailure(claimed.notificationId(), clock.instant());
            }
            repository.failReplay(
                    deadLetterId,
                    claimed.lockToken(),
                    auditId,
                    exception.getClass().getSimpleName(),
                    clock.instant());
            throw new IllegalStateException("Dead-letter replay failed; audit record was retained", exception);
        }
    }

    private String prepareReplayPayload(String rawPayload) {
        try {
            JsonNode body = objectMapper.readTree(rawPayload);
            if ("notification.dead_lettered".equals(body.path("eventType").asText())
                    && body.hasNonNull("notificationId")) {
                Long notificationId = body.get("notificationId").asLong();
                DeadLetterEvent deadLetterEvent = objectMapper.treeToValue(body, DeadLetterEvent.class);
                NotificationCreatedEvent retryEvent = new NotificationCreatedEvent(
                        UUID.randomUUID(),
                        "notification.retry_scheduled",
                        1,
                        notificationId,
                        deadLetterEvent.correlationId(),
                        deadLetterEvent.traceparent(),
                        clock.instant());
                return objectMapper.writeValueAsString(retryEvent);
            }
            return rawPayload;
        } catch (JsonProcessingException exception) {
            // A malformed poison message is replayed unchanged only after an operator fixes the consumer.
            return rawPayload;
        }
    }

    private void requireValue(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required for an audited replay");
        }
    }
}
