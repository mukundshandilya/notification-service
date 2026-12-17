package com.notification.worker;

import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

@Service
public class DeadLetterReplayService {

    private final DeadLetterRepository repository;
    private final SqsClient sqsClient;
    private final Clock clock;

    public DeadLetterReplayService(
            DeadLetterRepository repository,
            SqsClient sqsClient,
            Clock clock) {
        this.repository = repository;
        this.sqsClient = sqsClient;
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
        try {
            sqsClient.sendMessage(SendMessageRequest.builder()
                    .queueUrl(targetQueueUrl)
                    .messageBody(claimed.rawPayload())
                    .build());
            if (!repository.completeReplay(deadLetterId, claimed.lockToken(), auditId, clock.instant())) {
                throw new IllegalStateException("Dead-letter replay lease was lost after SQS accepted the message");
            }
        } catch (RuntimeException exception) {
            repository.failReplay(
                    deadLetterId,
                    claimed.lockToken(),
                    auditId,
                    exception.getClass().getSimpleName(),
                    clock.instant());
            throw new IllegalStateException("Dead-letter replay failed; audit record was retained", exception);
        }
    }

    private void requireValue(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required for an audited replay");
        }
    }
}
