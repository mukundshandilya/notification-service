package com.notification.worker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.outbox.NotificationCreatedEvent;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

@Component
@ConditionalOnProperty(name = "notification.worker.enabled", havingValue = "true")
public class SqsNotificationWorker {

    private static final Logger log = LoggerFactory.getLogger(SqsNotificationWorker.class);
    private static final Pattern VALID_TRACEPARENT =
            Pattern.compile("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
    private static final int MAX_VISIBILITY_SECONDS = 43_200;

    private final SqsClient sqsClient;
    private final NotificationDeliveryService deliveryService;
    private final ObjectMapper objectMapper;
    private final ThreadPoolTaskExecutor executor;
    private final String queueUrl;
    private final int waitTimeSeconds;
    private final int visibilityTimeoutSeconds;
    private final Semaphore permits;
    private final AtomicBoolean running = new AtomicBoolean(true);

    public SqsNotificationWorker(
            SqsClient sqsClient,
            NotificationDeliveryService deliveryService,
            ObjectMapper objectMapper,
            ThreadPoolTaskExecutor notificationWorkerExecutor,
            @Value("${notification.outbox.queue-url:}") String queueUrl,
            @Value("${notification.worker.wait-time-seconds:10}") int waitTimeSeconds,
            @Value("${notification.worker.visibility-timeout-seconds:120}") int visibilityTimeoutSeconds,
            @Value("${notification.worker.concurrency:4}") int concurrency) {
        if (queueUrl == null || queueUrl.isBlank()) {
            throw new IllegalStateException(
                    "notification.outbox.queue-url must be configured when the SQS worker is enabled");
        }
        this.sqsClient = sqsClient;
        this.deliveryService = deliveryService;
        this.objectMapper = objectMapper;
        this.executor = notificationWorkerExecutor;
        this.queueUrl = queueUrl;
        this.waitTimeSeconds = Math.max(0, Math.min(waitTimeSeconds, 20));
        this.visibilityTimeoutSeconds = Math.max(1, Math.min(visibilityTimeoutSeconds, MAX_VISIBILITY_SECONDS));
        this.permits = new Semaphore(Math.max(1, concurrency));
    }

    @Scheduled(fixedDelayString = "${notification.worker.poll-delay-ms:1000}")
    public void poll() {
        pollOnce();
    }

    public int pollOnce() {
        if (!running.get()) {
            return 0;
        }

        int availablePermits = permits.availablePermits();
        if (availablePermits == 0) {
            return 0;
        }

        var response = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(queueUrl)
                .maxNumberOfMessages(Math.min(10, availablePermits))
                .waitTimeSeconds(waitTimeSeconds)
                .visibilityTimeout(visibilityTimeoutSeconds)
                .messageAttributeNames("All")
                .build());

        int submitted = 0;
        for (Message message : response.messages()) {
            if (!permits.tryAcquire()) {
                break;
            }
            try {
                executor.execute(() -> {
                    try {
                        processMessage(message);
                    } catch (RuntimeException exception) {
                        log.error("Notification worker failed before acknowledgement; messageId={}",
                                message.messageId(), exception);
                    } finally {
                        permits.release();
                    }
                });
                submitted++;
            } catch (RejectedExecutionException exception) {
                permits.release();
                log.warn("Worker executor is saturated; message will become visible again; messageId={}",
                        message.messageId());
            }
        }
        return submitted;
    }

    public void processMessage(Message message) {
        final NotificationCreatedEvent event;
        try {
            event = objectMapper.readValue(message.body(), NotificationCreatedEvent.class);
        } catch (JsonProcessingException exception) {
            log.error("Invalid outbox event JSON; leaving message for queue redrive; messageId={}",
                    message.messageId());
            return;
        }

        if (event.eventId() == null
                || event.notificationId() == null
                || !("notification.created".equals(event.eventType())
                    || "notification.retry_scheduled".equals(event.eventType()))
                || event.schemaVersion() != 1
                || event.correlationId() == null
                || event.correlationId().isBlank()) {
            log.error("Unsupported or invalid outbox event; leaving message for queue redrive; messageId={}",
                    message.messageId());
            return;
        }

        MDC.put("requestId", event.correlationId());
        if (event.traceparent() != null && VALID_TRACEPARENT.matcher(event.traceparent()).matches()) {
            MDC.put("traceparent", event.traceparent());
        }

        try {
            DeliveryProcessingResult result = deliveryService.processNotification(event.notificationId());
            switch (result.disposition()) {
                case SENT, FAILED, DEAD_LETTERED, ALREADY_TERMINAL, RETRY_SCHEDULED ->
                        acknowledge(message);
                case ACTIVE_LEASE, NOT_READY -> defer(message, result.visibilityDelaySeconds());
                case NOT_FOUND -> defer(message, 30);
            }
        } finally {
            MDC.remove("requestId");
            MDC.remove("traceparent");
        }
    }

    private void acknowledge(Message message) {
        sqsClient.deleteMessage(DeleteMessageRequest.builder()
                .queueUrl(queueUrl)
                .receiptHandle(message.receiptHandle())
                .build());
    }

    private void defer(Message message, long requestedDelaySeconds) {
        int delay = (int) Math.max(1, Math.min(requestedDelaySeconds, MAX_VISIBILITY_SECONDS));
        sqsClient.changeMessageVisibility(ChangeMessageVisibilityRequest.builder()
                .queueUrl(queueUrl)
                .receiptHandle(message.receiptHandle())
                .visibilityTimeout(delay)
                .build());
    }

    @PreDestroy
    public void stop() {
        running.set(false);
    }
}
