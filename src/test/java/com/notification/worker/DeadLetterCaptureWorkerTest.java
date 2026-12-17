package com.notification.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.outbox.DeadLetterEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeadLetterCaptureWorkerTest {

    @Mock
    private SqsClient sqsClient;

    @Mock
    private DeadLetterCaptureService captureService;

    private ObjectMapper objectMapper;
    private DeadLetterCaptureWorker worker;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        worker = new DeadLetterCaptureWorker(
                sqsClient, objectMapper, captureService, "https://sqs/dlq", 0);
    }

    @Test
    void persistsProviderExhaustionAndDeletesOnlyAfterCapture() throws Exception {
        UUID eventId = UUID.randomUUID();
        String body = objectMapper.writeValueAsString(new DeadLetterEvent(
                eventId, "notification.dead_lettered", 1, 42L,
                "corr-42", null, "RETRY_EXHAUSTED", "attempts exhausted",
                Instant.parse("2026-12-17T10:00:00Z")));
        Message message = Message.builder()
                .messageId("sqs-message-42")
                .receiptHandle("receipt-42")
                .body(body)
                .attributes(Map.of(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT, "7"))
                .build();

        worker.processMessage(message);

        verify(captureService).capture(
                eq("sqs-message-42"),
                eq(eventId),
                eq(42L),
                eq(7),
                eq("corr-42"),
                eq("RETRY_EXHAUSTED"),
                matches("[0-9a-f]{64}"),
                eq(body));
        verify(sqsClient).deleteMessage(any(DeleteMessageRequest.class));
    }

    @Test
    void recordsMalformedPoisonMessageWithoutLoggingItsBody() {
        Message message = Message.builder()
                .messageId("poison-1")
                .receiptHandle("receipt-poison")
                .body("{not-json")
                .build();

        worker.processMessage(message);

        verify(captureService).capture(
                eq("poison-1"),
                isNull(),
                isNull(),
                eq(1),
                isNull(),
                eq("INVALID_DLQ_JSON"),
                matches("[0-9a-f]{64}"),
                eq("{not-json"));
        verify(sqsClient).deleteMessage(any(DeleteMessageRequest.class));
    }

    @Test
    void doesNotDeleteMessageWhenDurableCaptureFails() {
        Message message = Message.builder()
                .messageId("db-failure")
                .receiptHandle("receipt-db-failure")
                .body("{}")
                .build();
        doThrow(new IllegalStateException("database unavailable"))
                .when(captureService).capture(any(), any(), any(), anyInt(), any(), any(), any(), any());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> worker.processMessage(message))
                .isInstanceOf(IllegalStateException.class);
        verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
    }
}
