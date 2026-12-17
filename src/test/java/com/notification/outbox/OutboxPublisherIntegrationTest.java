package com.notification.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.dto.NotificationRequest;
import com.notification.model.Notification;
import com.notification.repository.NotificationRepository;
import com.notification.provider.FakeNotificationProvider;
import com.notification.provider.NotificationDeliveryCommand;
import com.notification.service.NotificationService;
import com.notification.worker.NotificationDeliveryService;
import com.notification.worker.DeadLetterCaptureService;
import com.notification.worker.DeadLetterCaptureWorker;
import com.notification.worker.DeadLetterRepository;
import com.notification.worker.DeadLetterReplayService;
import com.notification.worker.SqsNotificationWorker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.dao.DataAccessException;
import org.slf4j.MDC;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SqsException;

import java.time.Clock;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.UUID;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class OutboxPublisherIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final LocalStackContainer localStack =
            new LocalStackContainer(DockerImageName.parse("localstack/localstack:3.8.1"))
                    .withServices(LocalStackContainer.Service.SQS);

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private OutboxEventRepository outboxRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private NotificationDeliveryService notificationDeliveryService;

    @SpyBean
    private FakeNotificationProvider fakeNotificationProvider;

    @Autowired
    private DeadLetterCaptureService deadLetterCaptureService;

    @Autowired
    private DeadLetterRepository deadLetterRepository;

    @SpyBean
    private OutboxEventRepository outboxRepositorySpy;

    private SqsClient sqsClient;
    private String queueUrl;
    private String deadLetterQueueUrl;

    @BeforeEach
    void createQueue() {
        jdbcTemplate.execute("TRUNCATE TABLE dead_letter_audit, dead_letter_record, provider_delivery, idempotency_record, outbox_event, notification RESTART IDENTITY CASCADE");
        sqsClient = SqsClient.builder()
                .endpointOverride(localStack.getEndpointOverride(LocalStackContainer.Service.SQS))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(localStack.getAccessKey(), localStack.getSecretKey())))
                .region(Region.of(localStack.getRegion()))
                .build();
        deadLetterQueueUrl = sqsClient.createQueue(CreateQueueRequest.builder()
                .queueName("notification-dlq-" + UUID.randomUUID())
                .build()).queueUrl();
        String deadLetterArn = sqsClient.getQueueAttributes(GetQueueAttributesRequest.builder()
                .queueUrl(deadLetterQueueUrl)
                .attributeNames(QueueAttributeName.QUEUE_ARN)
                .build()).attributes().get(QueueAttributeName.QUEUE_ARN);
        String redrivePolicy = "{\"deadLetterTargetArn\":\"" + deadLetterArn
                + "\",\"maxReceiveCount\":\"2\"}";
        queueUrl = sqsClient.createQueue(CreateQueueRequest.builder()
                .queueName("notification-outbox-" + UUID.randomUUID())
                .attributes(Map.of(
                        QueueAttributeName.VISIBILITY_TIMEOUT, "1",
                        QueueAttributeName.REDRIVE_POLICY, redrivePolicy))
                .build()).queueUrl();
    }

    @AfterEach
    void closeQueueClient() {
        if (sqsClient != null) {
            if (queueUrl != null) {
                sqsClient.deleteQueue(request -> request.queueUrl(queueUrl));
            }
            if (deadLetterQueueUrl != null) {
                sqsClient.deleteQueue(request -> request.queueUrl(deadLetterQueueUrl));
            }
            sqsClient.close();
        }
    }

    @Test
    void publishesOutboxEventToSqsAndMarksItPublished() throws Exception {
        NotificationRequest request = request("outbox-success@example.com");
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        MDC.put("requestId", "outbox-correlation-1");
        MDC.put("traceparent", traceparent);
        var notification = notificationService.createNotification(request);
        MDC.remove("requestId");
        MDC.remove("traceparent");

        assertThat(outboxCount(notification.getId())).isEqualTo(1);

        OutboxPublisher publisher = publisher(sqsClient);
        assertThat(publisher.publishBatch(10)).isEqualTo(1);
        assertThat(outboxStatus(notification.getId())).isEqualTo("PUBLISHED");

        var received = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(queueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)
                .messageAttributeNames("All")
                .build());
        assertThat(received.messages()).hasSize(1);
        JsonNode event = objectMapper.readTree(received.messages().get(0).body());
        assertThat(event.get("eventType").asText()).isEqualTo("notification.created");
        assertThat(event.get("schemaVersion").asInt()).isEqualTo(1);
        assertThat(event.get("notificationId").asLong()).isEqualTo(notification.getId());
        assertThat(event.get("correlationId").asText()).isEqualTo("outbox-correlation-1");
        assertThat(event.get("traceparent").asText()).isEqualTo(traceparent);
    }

    @Test
    void endToEndApiOutboxSqsWorkerAndFakeProviderCompletesDelivery() throws Exception {
        NotificationRequest request = request("worker-e2e@example.com");
        var notification = notificationService.createNotification(request);

        OutboxPublisher publisher = publisher(sqsClient);
        assertThat(publisher.publishBatch(10)).isEqualTo(1);

        var received = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(queueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)
                .build());
        assertThat(received.messages()).hasSize(1);

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(0);
        executor.initialize();
        try {
            SqsNotificationWorker worker = new SqsNotificationWorker(
                    sqsClient, notificationDeliveryService, objectMapper, executor,
                    queueUrl, 0, 60, 1);
            worker.processMessage(received.messages().get(0));
        } finally {
            executor.shutdown();
            assertThat(executor.getThreadPoolExecutor().awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }

        assertThat(sqsClient.receiveMessage(receiveRequest -> receiveRequest
                .queueUrl(queueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)).messages()).isEmpty();
        assertThat(outboxStatus(notification.getId())).isEqualTo("PUBLISHED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM notification WHERE id = ?", String.class, notification.getId()))
                .isEqualTo("SENT");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM provider_delivery WHERE notification_id = ?",
                Integer.class, notification.getId())).isEqualTo(1);

        var duplicateOutcome = notificationDeliveryService.processNotification(notification.getId());
        assertThat(duplicateOutcome.disposition()).isEqualTo(
                com.notification.worker.DeliveryDisposition.ALREADY_TERMINAL);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM provider_delivery WHERE notification_id = ?",
                Integer.class, notification.getId())).isEqualTo(1);
    }

    @Test
    void concurrentDuplicateDeliveryClaimsOnlyOneProviderAttempt() throws Exception {
        var notification = notificationService.createNotification(request("worker-concurrent@example.com"));
        int concurrency = 8;
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(concurrency);
        try {
            List<Future<com.notification.worker.DeliveryProcessingResult>> futures = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for concurrent delivery start");
                    }
                    return notificationDeliveryService.processNotification(notification.getId());
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<com.notification.worker.DeliveryProcessingResult> results = new ArrayList<>();
            for (Future<com.notification.worker.DeliveryProcessingResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }

            assertThat(results.stream().filter(result ->
                    result.disposition() == com.notification.worker.DeliveryDisposition.SENT).count())
                    .isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM provider_delivery WHERE notification_id = ?",
                    Integer.class, notification.getId())).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT attempt_count FROM notification WHERE id = ?",
                    Integer.class, notification.getId())).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void providerIdempotencyProtectsCrashAfterProviderAcceptance() {
        var notification = notificationService.createNotification(request("worker-provider-crash@example.com"));
        Notification persistedNotification = notificationRepository.findById(notification.getId()).orElseThrow();
        var command = new NotificationDeliveryCommand(
                notification.getId(),
                persistedNotification.getChannel(),
                persistedNotification.getRecipient(),
                persistedNotification.getMessage(),
                "notification:" + notification.getId(),
                1);
        var firstAcceptance = fakeNotificationProvider.send(command);

        UUID abandonedLockToken = UUID.randomUUID();
        Instant expiredLease = Instant.now().minusSeconds(60);
        jdbcTemplate.update("""
                UPDATE notification
                SET status = 'PROCESSING',
                    attempt_count = 1,
                    delivery_lock_token = ?,
                    delivery_lease_until = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                abandonedLockToken,
                Timestamp.from(expiredLease),
                Timestamp.from(expiredLease),
                notification.getId());

        var recovered = notificationDeliveryService.processNotification(notification.getId());

        assertThat(recovered.disposition()).isEqualTo(
                com.notification.worker.DeliveryDisposition.SENT);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT provider_message_id FROM notification WHERE id = ?",
                String.class, notification.getId())).isEqualTo(firstAcceptance.providerMessageId());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM provider_delivery WHERE notification_id = ?",
                Integer.class, notification.getId())).isEqualTo(1);
    }

    @Test
    void dueRetryIsEnqueuedOnceAndPublishedAsRetryEvent() throws Exception {
        var notification = notificationService.createNotification(request("retry-scheduler@example.com"));
        Instant now = Instant.now();
        jdbcTemplate.update("""
                UPDATE notification
                SET status = 'RETRY_SCHEDULED',
                    attempt_count = 1,
                    next_attempt_at = ?,
                    updated_at = ?,
                    delivery_lease_until = NULL,
                    delivery_lock_token = NULL
                WHERE id = ?
                """,
                Timestamp.from(now.minusSeconds(1)),
                Timestamp.from(now.minusSeconds(1)),
                notification.getId());

        assertThat(outboxRepository.enqueueDueRetries(now, 10)).isEqualTo(1);
        assertThat(outboxRepository.enqueueDueRetries(now, 10)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM outbox_event
                WHERE notification_id = ?
                  AND event_type = 'notification.retry_scheduled'
                  AND event_sequence = 1
                """, Integer.class, notification.getId())).isEqualTo(1);

        jdbcTemplate.update("""
                UPDATE outbox_event
                SET status = 'PUBLISHED', published_at = ?, locked_until = NULL, lock_token = NULL
                WHERE notification_id = ? AND event_type = 'notification.created'
                """, Timestamp.from(now), notification.getId());

        assertThat(publisher(sqsClient).publishBatch(10)).isEqualTo(1);
        var message = sqsClient.receiveMessage(receiveRequest -> receiveRequest
                .queueUrl(queueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)).messages().get(0);
        JsonNode event = objectMapper.readTree(message.body());
        assertThat(event.get("eventType").asText()).isEqualTo("notification.retry_scheduled");
        assertThat(event.get("notificationId").asLong()).isEqualTo(notification.getId());
    }

    @Test
    void poisonMessageIsRedrivenToDlqAndCapturedDurably() {
        sqsClient.sendMessage(request -> request.queueUrl(queueUrl).messageBody("{not-json"));

        for (int attempt = 0; attempt < 5; attempt++) {
            var received = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .maxNumberOfMessages(1)
                    .waitTimeSeconds(1)
                    .visibilityTimeout(0)
                    .build());
            if (received.messages().isEmpty()) {
                break;
            }
            sqsClient.changeMessageVisibility(ChangeMessageVisibilityRequest.builder()
                    .queueUrl(queueUrl)
                    .receiptHandle(received.messages().get(0).receiptHandle())
                    .visibilityTimeout(0)
                    .build());
        }

        var deadLetterMessages = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(deadLetterQueueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)
                .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
                .build()).messages();
        assertThat(deadLetterMessages).hasSize(1);

        DeadLetterCaptureWorker captureWorker = new DeadLetterCaptureWorker(
                sqsClient, objectMapper, deadLetterCaptureService, deadLetterQueueUrl, 0);
        captureWorker.processMessage(deadLetterMessages.get(0));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT failure_code FROM dead_letter_record WHERE sqs_message_id = ?",
                String.class, deadLetterMessages.get(0).messageId())).isEqualTo("INVALID_DLQ_JSON");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT receive_count FROM dead_letter_record WHERE sqs_message_id = ?",
                Integer.class, deadLetterMessages.get(0).messageId())).isGreaterThanOrEqualTo(2);
    }

    @Test
    void exhaustedProviderRetriesPersistTerminalStateAndPublishToDlq() throws Exception {
        var notification = notificationService.createNotification(request("retry-exhausted@example.com"));
        UUID expiredLock = UUID.randomUUID();
        Instant expiredAt = Instant.now().minusSeconds(60);
        jdbcTemplate.update("""
                UPDATE notification
                SET status = 'PROCESSING',
                    attempt_count = 2,
                    delivery_lock_token = ?,
                    delivery_lease_until = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                expiredLock,
                Timestamp.from(expiredAt),
                Timestamp.from(expiredAt),
                notification.getId());

        doThrow(new com.notification.provider.TransientProviderException(
                "PROVIDER_UNAVAILABLE", "Provider remains unavailable"))
                .when(fakeNotificationProvider).send(any(NotificationDeliveryCommand.class));

        var result = notificationDeliveryService.processNotification(notification.getId());
        assertThat(result.disposition()).isEqualTo(
                com.notification.worker.DeliveryDisposition.DEAD_LETTERED);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM notification WHERE id = ?", String.class, notification.getId()))
                .isEqualTo("DEAD_LETTERED");

        jdbcTemplate.update("""
                UPDATE outbox_event
                SET status = 'PUBLISHED', published_at = ?
                WHERE notification_id = ? AND event_type = 'notification.created'
                """, Timestamp.from(Instant.now()), notification.getId());

        assertThat(publisher(sqsClient).publishBatch(10)).isEqualTo(1);
        var deadLetterMessage = sqsClient.receiveMessage(receiveRequest -> receiveRequest
                .queueUrl(deadLetterQueueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)).messages().get(0);
        JsonNode event = objectMapper.readTree(deadLetterMessage.body());
        assertThat(event.get("eventType").asText()).isEqualTo("notification.dead_lettered");
        assertThat(event.get("failureCode").asText()).isEqualTo("RETRY_EXHAUSTED");
        assertThat(event.get("notificationId").asLong()).isEqualTo(notification.getId());

        DeadLetterCaptureWorker captureWorker = new DeadLetterCaptureWorker(
                sqsClient, objectMapper, deadLetterCaptureService, deadLetterQueueUrl, 0);
        captureWorker.processMessage(deadLetterMessage);
        UUID deadLetterId = jdbcTemplate.queryForObject(
                "SELECT id FROM dead_letter_record WHERE notification_id = ?",
                UUID.class, notification.getId());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dead_letter_record WHERE id = ?", String.class, deadLetterId))
                .isEqualTo("OPEN");

        DeadLetterReplayService replayService = new DeadLetterReplayService(
                deadLetterRepository, sqsClient, objectMapper, Clock.systemUTC());
        replayService.replay(deadLetterId, "on-call-operator", "INC-456", queueUrl);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dead_letter_record WHERE id = ?", String.class, deadLetterId))
                .isEqualTo("REPLAYED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT result FROM dead_letter_audit WHERE dead_letter_id = ?",
                String.class, deadLetterId)).isEqualTo("SUCCESS");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM notification WHERE id = ?", String.class, notification.getId()))
                .isEqualTo("PENDING");

        // A redelivered DLQ message after successful capture/replay must not regress PENDING back to DEAD_LETTERED.
        deadLetterCaptureService.capture(
                deadLetterMessage.messageId(),
                UUID.fromString(event.get("eventId").asText()),
                notification.getId(),
                5,
                event.get("correlationId").asText(),
                event.get("failureCode").asText(),
                "duplicate-capture-payload-hash",
                deadLetterMessage.body());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM notification WHERE id = ?", String.class, notification.getId()))
                .isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dead_letter_record WHERE id = ?", String.class, deadLetterId))
                .isEqualTo("REPLAYED");

        var replayedMessage = sqsClient.receiveMessage(receiveRequest -> receiveRequest
                .queueUrl(queueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)).messages().get(0);
        assertThat(objectMapper.readTree(replayedMessage.body()).get("eventType").asText())
                .isEqualTo("notification.retry_scheduled");
    }

    @Test
    void failedPublishRemainsRetryableAndCanBePublishedLater() {
        NotificationRequest request = request("outbox-retry@example.com");
        var notification = notificationService.createNotification(request);

        SqsClient failingClient = mock(SqsClient.class);
        doThrow(SqsException.builder().message("simulated SQS failure").build())
                .when(failingClient).sendMessage(any(SendMessageRequest.class));

        OutboxPublisher failingPublisher = publisher(failingClient);
        assertThat(failingPublisher.publishBatch(10)).isZero();
        assertThat(outboxStatus(notification.getId())).isEqualTo("PENDING");
        assertThat(outboxAttemptCount(notification.getId())).isEqualTo(1);

        jdbcTemplate.update("UPDATE outbox_event SET available_at = ? WHERE notification_id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), notification.getId());

        OutboxPublisher recoveredPublisher = publisher(sqsClient);
        assertThat(recoveredPublisher.publishBatch(10)).isEqualTo(1);
        assertThat(outboxStatus(notification.getId())).isEqualTo("PUBLISHED");
        assertThat(sqsClient.receiveMessage(receiveRequest -> receiveRequest
                .queueUrl(queueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)).messages()).hasSize(1);
    }

    @Test
    void expiredPublisherLeaseCanBeReclaimedAfterProcessCrash() {
        var notification = notificationService.createNotification(request("outbox-lease@example.com"));
        Instant firstClaimTime = Instant.now();

        var firstClaim = outboxRepository.claimBatch(1, firstClaimTime, java.time.Duration.ofSeconds(1));
        assertThat(firstClaim).hasSize(1);
        assertThat(firstClaim.get(0).eventId()).isNotNull();
        assertThat(firstClaim.get(0).attemptCount()).isEqualTo(1);

        jdbcTemplate.update("UPDATE outbox_event SET locked_until = ? WHERE event_id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), firstClaim.get(0).eventId());

        var reclaimed = outboxRepository.claimBatch(1, Instant.now(), java.time.Duration.ofSeconds(30));
        assertThat(reclaimed).hasSize(1);
        assertThat(reclaimed.get(0).eventId()).isEqualTo(firstClaim.get(0).eventId());
        assertThat(reclaimed.get(0).attemptCount()).isEqualTo(2);
        assertThat(reclaimed.get(0).lockToken()).isNotEqualTo(firstClaim.get(0).lockToken());
        assertThat(outboxStatus(notification.getId())).isEqualTo("IN_PROGRESS");
    }

    @Test
    void notificationAndOutboxRollbackTogetherWhenOutboxInsertFails() {
        doThrow(new IllegalStateException("simulated outbox storage failure"))
                .when(outboxRepositorySpy).enqueueNotificationCreated(any(Notification.class));

        NotificationRequest request = request("outbox-atomic@example.com");
        assertThatThrownBy(() -> notificationService.createNotification(request))
                .isInstanceOf(DataAccessException.class)
                .hasRootCauseMessage("simulated outbox storage failure");

        Integer notificationCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE recipient = ?",
                Integer.class, request.getRecipient());
        assertThat(notificationCount).isZero();
    }

    private OutboxPublisher publisher(SqsClient client) {
        return new OutboxPublisher(outboxRepository, client, Clock.systemUTC(), queueUrl, deadLetterQueueUrl, 30, 10);
    }

    private NotificationRequest request(String recipient) {
        NotificationRequest request = new NotificationRequest();
        request.setRecipient(recipient);
        request.setMessage("Outbox integration test");
        return request;
    }

    private int outboxCount(Long notificationId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE notification_id = ?",
                Integer.class, notificationId);
    }

    private String outboxStatus(Long notificationId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM outbox_event WHERE notification_id = ?",
                String.class, notificationId);
    }

    private int outboxAttemptCount(Long notificationId) {
        return jdbcTemplate.queryForObject(
                "SELECT attempt_count FROM outbox_event WHERE notification_id = ?",
                Integer.class, notificationId);
    }
}
