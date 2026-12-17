package com.notification.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.outbox.NotificationCreatedEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import org.mockito.ArgumentCaptor;
import static org.mockito.Mockito.*;

class SqsNotificationWorkerTest {

    @Test
    void pollingIsBoundedByWorkerConcurrencyAndStopsCleanly() throws Exception {
        SqsClient sqsClient = mock(SqsClient.class);
        NotificationDeliveryService deliveryService = mock(NotificationDeliveryService.class);
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(0);
        executor.initialize();

        String body = objectMapper.writeValueAsString(new NotificationCreatedEvent(
                UUID.randomUUID(), "notification.created", 1, 42L,
                "correlation-test", null, Instant.parse("2026-12-17T10:00:00Z")));
        List<Message> messages = List.of(
                message("m1", "r1", body),
                message("m2", "r2", body),
                message("m3", "r3", body));
        when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class)))
                .thenReturn(ReceiveMessageResponse.builder().messages(messages).build());

        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        when(deliveryService.processNotification(anyLong())).thenAnswer(invocation -> {
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
            active.decrementAndGet();
            return new DeliveryProcessingResult(DeliveryDisposition.SENT, 0);
        });

        SqsNotificationWorker worker = new SqsNotificationWorker(
                sqsClient, deliveryService, objectMapper, executor,
                "http://localhost/queue", 0, 60, 2);

        try {
            assertThat(worker.pollOnce()).isEqualTo(2);
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(maxActive.get()).isEqualTo(2);

            worker.stop();
            assertThat(worker.pollOnce()).isZero();
            verify(sqsClient, times(1)).receiveMessage(any(ReceiveMessageRequest.class));
        } finally {
            release.countDown();
            executor.shutdown();
            assertThat(executor.getThreadPoolExecutor().awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void acknowledgesOriginalMessageAfterRetryStateIsDurablyScheduled() throws Exception {
        SqsClient sqsClient = mock(SqsClient.class);
        NotificationDeliveryService deliveryService = mock(NotificationDeliveryService.class);
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(0);
        executor.initialize();

        String body = objectMapper.writeValueAsString(new NotificationCreatedEvent(
                UUID.randomUUID(), "notification.created", 1, 44L,
                "correlation-test", null, Instant.parse("2026-12-17T10:00:00Z")));
        Message message = message("m-retry", "r-retry", body);
        when(deliveryService.processNotification(44L))
                .thenReturn(new DeliveryProcessingResult(DeliveryDisposition.RETRY_SCHEDULED, 1));

        SqsNotificationWorker worker = new SqsNotificationWorker(
                sqsClient, deliveryService, objectMapper, executor,
                "http://localhost/queue", 0, 120, 1);

        try {
            worker.processMessage(message);
            ArgumentCaptor<software.amazon.awssdk.services.sqs.model.DeleteMessageRequest> deleteCaptor =
                    ArgumentCaptor.forClass(software.amazon.awssdk.services.sqs.model.DeleteMessageRequest.class);
            verify(sqsClient).deleteMessage(deleteCaptor.capture());
            assertThat(deleteCaptor.getValue().receiptHandle()).isEqualTo("r-retry");
            verify(sqsClient, never()).changeMessageVisibility(any(
                    software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest.class));
        } finally {
            executor.shutdown();
            assertThat(executor.getThreadPoolExecutor().awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void defersMessageWhenAnotherWorkerOwnsTheDeliveryLease() throws Exception {
        SqsClient sqsClient = mock(SqsClient.class);
        NotificationDeliveryService deliveryService = mock(NotificationDeliveryService.class);
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(0);
        executor.initialize();

        String body = objectMapper.writeValueAsString(new NotificationCreatedEvent(
                UUID.randomUUID(), "notification.created", 1, 43L,
                "correlation-test", null, Instant.parse("2026-12-17T10:00:00Z")));
        Message message = message("m-active", "r-active", body);
        when(deliveryService.processNotification(43L))
                .thenReturn(new DeliveryProcessingResult(DeliveryDisposition.ACTIVE_LEASE, 25));

        SqsNotificationWorker worker = new SqsNotificationWorker(
                sqsClient, deliveryService, objectMapper, executor,
                "http://localhost/queue", 0, 60, 1);

        try {
            worker.processMessage(message);
            ArgumentCaptor<ChangeMessageVisibilityRequest> visibilityCaptor =
                    ArgumentCaptor.forClass(ChangeMessageVisibilityRequest.class);
            verify(sqsClient).changeMessageVisibility(visibilityCaptor.capture());
            assertThat(visibilityCaptor.getValue().visibilityTimeout()).isEqualTo(25);
            assertThat(visibilityCaptor.getValue().receiptHandle()).isEqualTo("r-active");
            verify(sqsClient, never()).deleteMessage(any(software.amazon.awssdk.services.sqs.model.DeleteMessageRequest.class));
        } finally {
            executor.shutdown();
            assertThat(executor.getThreadPoolExecutor().awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private Message message(String messageId, String receiptHandle, String body) {
        return Message.builder()
                .messageId(messageId)
                .receiptHandle(receiptHandle)
                .body(body)
                .build();
    }
}
