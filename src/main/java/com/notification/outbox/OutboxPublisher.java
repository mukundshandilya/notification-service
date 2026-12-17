package com.notification.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "notification.outbox.publisher.enabled", havingValue = "true")
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final Duration DEFAULT_LEASE = Duration.ofSeconds(30);
    private static final String SAFE_ERROR_DETAIL =
            "SQS publish failed; inspect publisher logs using the outbox event ID";

    private final OutboxEventRepository outboxRepository;
    private final SqsClient sqsClient;
    private final Clock clock;
    private final String queueUrl;

    private final String deadLetterQueueUrl;
    private final Duration leaseDuration;
    private final int batchSize;

    public OutboxPublisher(
            OutboxEventRepository outboxRepository,
            SqsClient sqsClient,
            Clock clock,
            @Value("${notification.outbox.queue-url:}") String queueUrl,
            @Value("${notification.outbox.dlq-queue-url:}") String deadLetterQueueUrl,
            @Value("${notification.outbox.lease-seconds:30}") long leaseSeconds,
            @Value("${notification.outbox.batch-size:10}") int batchSize) {
        if (queueUrl == null || queueUrl.isBlank()) {
            throw new IllegalStateException(
                    "notification.outbox.queue-url must be configured when the outbox publisher is enabled");
        }
        this.outboxRepository = outboxRepository;
        this.sqsClient = sqsClient;
        this.clock = clock;
        this.queueUrl = queueUrl;
        this.deadLetterQueueUrl = deadLetterQueueUrl;
        this.leaseDuration = leaseSeconds > 0 ? Duration.ofSeconds(leaseSeconds) : DEFAULT_LEASE;
        this.batchSize = Math.max(1, batchSize);
    }

    @Scheduled(fixedDelayString = "${notification.outbox.poll-delay-ms:1000}")
    public void publishDueEvents() {
        publishBatch(batchSize);
    }

    public int publishBatch(int requestedBatchSize) {
        Instant claimTime = clock.instant();
        var events = outboxRepository.claimBatch(
                Math.max(1, requestedBatchSize), claimTime, leaseDuration);
        int published = 0;

        for (ClaimedOutboxEvent event : events) {
            try {
                String targetQueueUrl = "notification.dead_lettered".equals(event.eventType())
                        ? deadLetterQueueUrl
                        : queueUrl;
                if (targetQueueUrl == null || targetQueueUrl.isBlank()) {
                    throw new IllegalStateException(
                            "SQS dead-letter queue URL must be configured to publish exhausted notifications");
                }
                sqsClient.sendMessage(SendMessageRequest.builder()
                        .queueUrl(targetQueueUrl)
                        .messageBody(event.payload())
                        .messageAttributes(Map.of(
                                "eventId", stringAttribute(event.eventId().toString()),
                                "correlationId", stringAttribute(event.correlationId())))
                        .build());

                if (outboxRepository.markPublished(
                        event.eventId(), event.lockToken(), clock.instant())) {
                    published++;
                } else {
                    log.warn("Outbox publish succeeded but lease ownership was lost; eventId={}",
                            event.eventId());
                }
            } catch (RuntimeException exception) {
                Duration retryDelay = retryDelay(event.attemptCount());
                boolean rescheduled = outboxRepository.markRetryable(
                        event.eventId(),
                        event.lockToken(),
                        clock.instant().plus(retryDelay),
                        exception.getClass().getSimpleName(),
                        SAFE_ERROR_DETAIL);
                log.error("Failed to publish outbox event id={}, attempt={}, retryScheduled={}",
                        event.eventId(), event.attemptCount(), rescheduled, exception);
            }
        }
        return published;
    }

    private MessageAttributeValue stringAttribute(String value) {
        return MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(value)
                .build();
    }

    private Duration retryDelay(int attemptCount) {
        int shift = Math.min(Math.max(attemptCount - 1, 0), 6);
        long seconds = Math.min(5L << shift, 300L);
        return Duration.ofSeconds(seconds);
    }
}
