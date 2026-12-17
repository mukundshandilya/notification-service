package com.notification.repository;

import com.notification.model.Notification;
import com.notification.model.NotificationStatus;
import com.notification.dto.NotificationRequest;
import com.notification.dto.PageResponse;
import com.notification.exception.IdempotencyConflictException;
import com.notification.service.NotificationCreationResult;
import com.notification.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.dao.DataIntegrityViolationException;
import org.flywaydb.core.Flyway;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.UUID;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class NotificationRepositoryIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private NotificationService notificationService;

    @Test
    void sameKeyAndSamePayloadReturnsOriginalNotification() {
        NotificationRequest request = request("idempotent-same@example.com", "same payload");
        NotificationCreationResult first = notificationService.createNotification(request, "same-key-001");
        NotificationCreationResult replay = notificationService.createNotification(request, "same-key-001");

        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.response().getId()).isEqualTo(first.response().getId());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notification WHERE recipient = ?", Integer.class, request.getRecipient())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM idempotency_record WHERE idempotency_key = ?", Integer.class, "same-key-001")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE notification_id = ?", Integer.class, first.response().getId())).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentPayloadReturnsConflictWithoutCreatingDuplicate() {
        NotificationRequest firstRequest = request("idempotent-conflict@example.com", "original payload");
        notificationService.createNotification(firstRequest, "conflict-key-001");
        NotificationRequest differentRequest = request("idempotent-conflict@example.com", "changed payload");

        assertThatThrownBy(() -> notificationService.createNotification(differentRequest, "conflict-key-001"))
                .isInstanceOf(IdempotencyConflictException.class);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notification WHERE recipient = ?", Integer.class, firstRequest.getRecipient())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE notification_id = (SELECT id FROM notification WHERE recipient = ?)", Integer.class, firstRequest.getRecipient())).isEqualTo(1);
    }

    @Test
    void concurrentSameKeyRequestsCreateExactlyOneNotification() throws Exception {
        int requestCount = 8;
        NotificationRequest request = request("idempotent-concurrent@example.com", "concurrent payload");
        CountDownLatch ready = new CountDownLatch(requestCount);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        try {
            List<Future<NotificationCreationResult>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < requestCount; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for concurrent start");
                    }
                    return notificationService.createNotification(request, "concurrent-key-001");
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<NotificationCreationResult> results = new java.util.ArrayList<>();
            for (Future<NotificationCreationResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            Set<Long> notificationIds = results.stream()
                    .map(result -> result.response().getId())
                    .collect(Collectors.toSet());
            assertThat(notificationIds).hasSize(1);
            assertThat(results.stream().filter(result -> !result.replayed()).count()).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notification WHERE recipient = ?", Integer.class, request.getRecipient())).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM idempotency_record WHERE idempotency_key = ?", Integer.class, "concurrent-key-001")).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE notification_id = (SELECT id FROM notification WHERE recipient = ?)", Integer.class, request.getRecipient())).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void expiredKeyCanBeReusedAsANewOperation() {
        NotificationRequest firstRequest = request("idempotent-expired@example.com", "first payload");
        NotificationCreationResult first = notificationService.createNotification(firstRequest, "expired-key-001");
        Instant expiredCreatedAt = Instant.now().minusSeconds(172_800);
        Instant expiredAt = Instant.now().minusSeconds(86_400);
        jdbcTemplate.update("UPDATE idempotency_record SET created_at = ?, expires_at = ? WHERE idempotency_key = ?",
                Timestamp.from(expiredCreatedAt), Timestamp.from(expiredAt), "expired-key-001");
        NotificationRequest nextRequest = request("idempotent-expired@example.com", "second payload");

        NotificationCreationResult second = notificationService.createNotification(nextRequest, "expired-key-001");

        assertThat(second.replayed()).isFalse();
        assertThat(second.response().getId()).isNotEqualTo(first.response().getId());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notification WHERE recipient = ?", Integer.class, firstRequest.getRecipient())).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE notification_id IN (SELECT id FROM notification WHERE recipient = ?)", Integer.class, firstRequest.getRecipient())).isEqualTo(2);
    }

    private NotificationRequest request(String recipient, String message) {
        NotificationRequest request = new NotificationRequest();
        request.setRecipient(recipient);
        request.setMessage(message);
        return request;
    }
    @Test
    void savesAndLoadsNotificationFromMigratedPostgresSchema() {
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        Notification notification =
                new Notification("integration@example.com", "PostgreSQL integration", now, now);

        Notification saved = notificationRepository.saveAndFlush(notification);

        assertThat(saved.getId()).isNotNull();
        assertThat(notificationRepository.findById(saved.getId()))
                .isPresent()
                .get()
                .extracting(Notification::getRecipient)
                .isEqualTo("integration@example.com");
        assertThat(notificationRepository.findById(saved.getId()).orElseThrow().getCreatedAt())
                .isEqualTo(now);
    }

    @Test
    void findsNotificationsByStatus() {
        Instant now = Instant.now();
        notificationRepository.saveAndFlush(
                new Notification("pending@example.com", "Pending message", now, now));

        Page<Notification> pending =
                notificationRepository.findByStatusAndTenantId(NotificationStatus.PENDING,
                        UUID.fromString("00000000-0000-0000-0000-000000000001"),
                        PageRequest.of(0, 10, Sort.by(
                                Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));

        assertThat(pending.getContent())
                .extracting(Notification::getRecipient)
                .contains("pending@example.com");
    }

    @Test
    void paginatesStatusResultsDeterministicallyWhenCreatedAtTies() {
        Instant sameTimestamp = Instant.parse("2026-12-17T10:00:00Z");
        Notification first = notificationRepository.saveAndFlush(
                new Notification("page-one@example.com", "One", sameTimestamp, sameTimestamp));
        Notification second = notificationRepository.saveAndFlush(
                new Notification("page-two@example.com", "Two", sameTimestamp, sameTimestamp));
        Notification third = notificationRepository.saveAndFlush(
                new Notification("page-three@example.com", "Three", sameTimestamp, sameTimestamp));
        jdbcTemplate.update("""
                UPDATE notification SET status = 'DEAD_LETTERED'
                WHERE id IN (?, ?, ?)
                """, first.getId(), second.getId(), third.getId());

        PageResponse<com.notification.dto.NotificationResponse> firstPage =
                notificationService.getNotificationByStatus(NotificationStatus.DEAD_LETTERED, 0, 2);
        PageResponse<com.notification.dto.NotificationResponse> secondPage =
                notificationService.getNotificationByStatus(NotificationStatus.DEAD_LETTERED, 1, 2);

        assertThat(firstPage.content()).extracting(com.notification.dto.NotificationResponse::getId)
                .containsExactly(third.getId(), second.getId());
        assertThat(secondPage.content()).extracting(com.notification.dto.NotificationResponse::getId)
                .containsExactly(first.getId());
        assertThat(firstPage.totalElements()).isEqualTo(3);
        assertThat(firstPage.totalPages()).isEqualTo(2);
        assertThat(firstPage.first()).isTrue();
        assertThat(firstPage.last()).isFalse();
        assertThat(secondPage.first()).isFalse();
        assertThat(secondPage.last()).isTrue();
        assertThat(firstPage.content().get(0).getClass().getDeclaredFields())
                .noneMatch(field -> field.getName().equals("recipient") || field.getName().equals("message"));
    }

    @Test
    void createsCompositeIndexForStatusPagination() {
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM pg_indexes
                WHERE schemaname = current_schema()
                  AND tablename = 'notification'
                  AND indexname = 'idx_notification_status_created_id'
                """, Integer.class)).isEqualTo(1);
    }

    @Test
    void baselinesAndUpgradesExistingLegacySchemaWithoutLosingRows() throws Exception {
        String schema = "legacy_upgrade_test";
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
            statement.execute("CREATE TABLE legacy_upgrade_test.notification (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, recipient VARCHAR(255), message VARCHAR(255), status VARCHAR(255), created_at TIMESTAMP WITHOUT TIME ZONE, updated_at TIMESTAMP WITHOUT TIME ZONE)");
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO legacy_upgrade_test.notification (recipient, message, status, created_at, updated_at) VALUES (?, ?, 'SENT', TIMESTAMP '2026-12-17 09:00:00', TIMESTAMP '2026-12-17 09:05:00')")) {
                insert.setString(1, "legacy@example.com");
                insert.setString(2, "Already delivered");
                insert.executeUpdate();
            }
        }

        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema)
                .defaultSchema(schema)
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .load()
                .migrate();

        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("SET search_path TO " + schema);
            try (ResultSet result = statement.executeQuery("SELECT status, channel, sent_at, (SELECT data_type FROM information_schema.columns WHERE table_schema = 'legacy_upgrade_test' AND table_name = 'notification' AND column_name = 'created_at') AS created_at_type FROM notification WHERE recipient = 'legacy@example.com'")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getString("status")).isEqualTo("SENT");
            assertThat(result.getString("channel")).isEqualTo("EMAIL");
            assertThat(result.getTimestamp("sent_at")).isNotNull();
            assertThat(result.getString("created_at_type")).isEqualTo("timestamp with time zone");
            }
        }
    }
    @Test
    void migrationCreatesLifecycleIndex() {
        Integer indexCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_indexes WHERE schemaname = 'public' AND indexname = 'idx_notification_status_next_attempt'",
                Integer.class);
        assertThat(indexCount).isEqualTo(1);
    }

    @Test
    void databaseRejectsUnknownLifecycleStatus() {
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO notification
                    (recipient, message, status, channel, attempt_count, created_at, updated_at)
                VALUES (?, ?, 'UNKNOWN', 'EMAIL', 0, ?, ?)
                """, "invalid@example.com", "invalid status", Timestamp.from(now), Timestamp.from(now)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseRejectsNegativeAttemptCount() {
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO notification
                    (recipient, message, status, channel, attempt_count, created_at, updated_at)
                VALUES (?, ?, 'PENDING', 'EMAIL', -1, ?, ?)
                """, "invalid@example.com", "negative attempts", Timestamp.from(now), Timestamp.from(now)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
