package com.notification.repository;

import com.notification.model.Notification;
import com.notification.model.NotificationStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.dao.DataIntegrityViolationException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;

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

        List<Notification> pending =
                notificationRepository.findByStatus(NotificationStatus.PENDING);

        assertThat(pending)
                .extracting(Notification::getRecipient)
                .contains("pending@example.com");
    }

    @Test
    void migrationCreatesLifecycleIndex() {
        Integer indexCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_indexes WHERE indexname = 'idx_notification_status_next_attempt'",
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
                """, "invalid@example.com", "invalid status", now, now))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseRejectsNegativeAttemptCount() {
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO notification
                    (recipient, message, status, channel, attempt_count, created_at, updated_at)
                VALUES (?, ?, 'PENDING', 'EMAIL', -1, ?, ?)
                """, "invalid@example.com", "negative attempts", now, now))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
