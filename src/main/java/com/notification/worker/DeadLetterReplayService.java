package com.notification.worker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.outbox.DeadLetterEvent;
import com.notification.outbox.NotificationCreatedEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Profile;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

@Service
@Profile("dlq-admin")
@ConditionalOnProperty(name = "notification.dlq.replay.enabled", havingValue = "true")
public class DeadLetterReplayService {

    private final DeadLetterRepository repository;
    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public DeadLetterReplayService(
            DeadLetterRepository repository,
            SqsClient sqsClient,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = repository;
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
            PreparedReplayPayload prepared = prepareReplayPayload(claimed);
            notificationReset = prepared.notificationReset();
            sqsClient.sendMessage(SendMessageRequest.builder()
                    .queueUrl(targetQueueUrl)
                    .messageBody(prepared.payload())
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

    private PreparedReplayPayload prepareReplayPayload(DeadLetterReplayRecord record) {
        final JsonNode body;
        try {
            body = objectMapper.readTree(record.rawPayload());
        } catch (JsonProcessingException exception) {
            // Invalid JSON can only be replayed unchanged after the consumer defect is corrected.
            return new PreparedReplayPayload(record.rawPayload(), false);
        }

        Long notificationId = record.notificationId();
        if (notificationId == null && body.hasNonNull("notificationId")) {
            notificationId = body.get("notificationId").asLong();
        }
        boolean notificationReset = false;
        if (notificationId != null) {
            if (!repository.resetDeadLetteredForReplay(notificationId, clock.instant())) {
                throw new IllegalStateException(
                        "Notification is not dead-lettered or pending; refusing to replay a terminal delivery");
            }
            notificationReset = true;
        }

        if ("notification.dead_lettered".equals(body.path("eventType").asText())) {
            if (notificationId == null) {
                throw new IllegalStateException("Exhausted notification event is missing notificationId");
            }
            try {
                DeadLetterEvent deadLetterEvent = objectMapper.treeToValue(body, DeadLetterEvent.class);
                NotificationCreatedEvent retryEvent = new NotificationCreatedEvent(
                        UUID.randomUUID(),
                        "notification.retry_scheduled",
                        1,
                        notificationId,
                        deadLetterEvent.correlationId(),
                        deadLetterEvent.traceparent(),
                        clock.instant());
                return new PreparedReplayPayload(objectMapper.writeValueAsString(retryEvent), notificationReset);
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Dead-letter event could not be converted into a retry event", exception);
            }
        }
        return new PreparedReplayPayload(record.rawPayload(), notificationReset);
    }

    private void requireValue(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required for an audited replay");
        }
    }

    private record PreparedReplayPayload(String payload, boolean notificationReset) {
    }
}
