package com.notification.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.outbox.DeadLetterEvent;
import com.notification.outbox.NotificationCreatedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "notification.worker.dlq-capture-enabled", havingValue = "true")
public class DeadLetterCaptureWorker {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterCaptureWorker.class);

    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper;
    private final DeadLetterCaptureService captureService;
    private final String queueUrl;
    private final int waitTimeSeconds;

    public DeadLetterCaptureWorker(
            SqsClient sqsClient,
            ObjectMapper objectMapper,
            DeadLetterCaptureService captureService,
            @Value("${notification.outbox.dlq-queue-url:}") String queueUrl,
            @Value("${notification.worker.dlq-wait-time-seconds:10}") int waitTimeSeconds) {
        if (queueUrl == null || queueUrl.isBlank()) {
            throw new IllegalStateException(
                    "notification.outbox.dlq-queue-url must be configured when DLQ capture is enabled");
        }
        this.sqsClient = sqsClient;
        this.objectMapper = objectMapper;
        this.captureService = captureService;
        this.queueUrl = queueUrl;
        this.waitTimeSeconds = Math.max(0, Math.min(waitTimeSeconds, 20));
    }

    @Scheduled(fixedDelayString = "${notification.worker.dlq-poll-delay-ms:1000}")
    public void poll() {
        pollOnce();
    }

    public int pollOnce() {
        var response = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(queueUrl)
                .maxNumberOfMessages(10)
                .waitTimeSeconds(waitTimeSeconds)
                .visibilityTimeout(60)
                .messageAttributeNames("All")
                .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
                .build());
        int captured = 0;
        for (Message message : response.messages()) {
            processMessage(message);
            captured++;
        }
        return captured;
    }

    public void processMessage(Message message) {
        UUID eventId = null;
        Long notificationId = null;
        String correlationId = null;
        String failureCode = "MAX_RECEIVE_COUNT_EXCEEDED";

        try {
            JsonNode body = objectMapper.readTree(message.body());
            String eventType = body.path("eventType").asText("");
            if ("notification.dead_lettered".equals(eventType)) {
                DeadLetterEvent event = objectMapper.treeToValue(body, DeadLetterEvent.class);
                eventId = event.eventId();
                notificationId = event.notificationId();
                correlationId = event.correlationId();
                failureCode = event.failureCode() == null ? "RETRY_EXHAUSTED" : event.failureCode();
            } else if (body.hasNonNull("eventId") && body.hasNonNull("notificationId")) {
                NotificationCreatedEvent event = objectMapper.treeToValue(body, NotificationCreatedEvent.class);
                eventId = event.eventId();
                notificationId = event.notificationId();
                correlationId = event.correlationId();
            } else {
                failureCode = "INVALID_DLQ_EVENT";
            }
        } catch (Exception exception) {
            failureCode = "INVALID_DLQ_JSON";
            log.warn("Could not parse dead-letter message; messageId={}", message.messageId());
        }

        if (correlationId == null || correlationId.isBlank()) {
            var correlationAttribute = message.messageAttributes().get("correlationId");
            correlationId = correlationAttribute == null ? null : correlationAttribute.stringValue();
        }

        int receiveCount = parseReceiveCount(message);
        String payloadHash = sha256(message.body());
        captureService.capture(
                message.messageId(),
                eventId,
                notificationId,
                receiveCount,
                correlationId,
                failureCode,
                payloadHash,
                message.body());

        sqsClient.deleteMessage(DeleteMessageRequest.builder()
                .queueUrl(queueUrl)
                .receiptHandle(message.receiptHandle())
                .build());
        log.warn("Captured SQS dead-letter message; messageId={}, receiveCount={}, failureCode={}",
                message.messageId(), receiveCount, failureCode);
    }

    private int parseReceiveCount(Message message) {
        String value = message.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT);
        if (value == null) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(value));
        } catch (NumberFormatException exception) {
            return 1;
        }
    }

    private String sha256(String payload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
