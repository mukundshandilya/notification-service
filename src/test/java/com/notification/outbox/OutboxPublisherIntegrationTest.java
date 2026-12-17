package com.notification.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notification.dto.NotificationRequest;
import com.notification.exception.NotificationInsertException;
import com.notification.model.Notification;
import com.notification.service.NotificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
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
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SqsException;

import java.time.Clock;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.UUID;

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
    private OutboxEventRepository outboxRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @SpyBean
    private OutboxEventRepository outboxRepositorySpy;

    private SqsClient sqsClient;
    private String queueUrl;

    @BeforeEach
    void createQueue() {
        sqsClient = SqsClient.builder()
                .endpointOverride(localStack.getEndpointOverride(LocalStackContainer.Service.SQS))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(localStack.getAccessKey(), localStack.getSecretKey())))
                .region(Region.of(localStack.getRegion()))
                .build();
        queueUrl = sqsClient.createQueue(CreateQueueRequest.builder()
                .queueName("notification-outbox-" + UUID.randomUUID())
                .build()).queueUrl();
    }

    @AfterEach
    void closeQueueClient() {
        if (sqsClient != null) {
            if (queueUrl != null) {
                sqsClient.deleteQueue(request -> request.queueUrl(queueUrl));
            }
            sqsClient.close();
        }
    }

    @Test
    void publishesOutboxEventToSqsAndMarksItPublished() throws Exception {
        NotificationRequest request = request("outbox-success@example.com");
        var notification = notificationService.createNotification(request);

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
        assertThat(event.get("correlationId").asText()).isNotBlank();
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
        assertThat(sqsClient.receiveMessage(request -> request
                .queueUrl(queueUrl)
                .maxNumberOfMessages(1)
                .waitTimeSeconds(1)).messages()).hasSize(1);
    }

    @Test
    void notificationAndOutboxRollbackTogetherWhenOutboxInsertFails() {
        doThrow(new IllegalStateException("simulated outbox storage failure"))
                .when(outboxRepositorySpy).enqueueNotificationCreated(any(Notification.class));

        NotificationRequest request = request("outbox-atomic@example.com");
        assertThatThrownBy(() -> notificationService.createNotification(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("simulated outbox storage failure");

        Integer notificationCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE recipient = ?",
                Integer.class, request.getRecipient());
        assertThat(notificationCount).isZero();
    }

    private OutboxPublisher publisher(SqsClient client) {
        return new OutboxPublisher(outboxRepository, client, Clock.systemUTC(), queueUrl, 30, 10);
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
