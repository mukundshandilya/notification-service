package com.notification.repository;

import com.notification.model.Notification;
import com.notification.model.NotificationStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
    }

    @Autowired
    private NotificationRepository notificationRepository;

    @Test
    void savesAndLoadsNotificationFromPostgres() {
        Notification notification =
                new Notification("integration@example.com", "PostgreSQL integration", null, null);

        Notification saved = notificationRepository.saveAndFlush(notification);

        assertThat(saved.getId()).isNotNull();
        assertThat(notificationRepository.findById(saved.getId()))
                .isPresent()
                .get()
                .extracting(Notification::getRecipient)
                .isEqualTo("integration@example.com");
    }

    @Test
    void findsNotificationsByStatus() {
        notificationRepository.saveAndFlush(
                new Notification("pending@example.com", "Pending message", null, null));

        List<Notification> pending =
                notificationRepository.findByStatus(NotificationStatus.PENDING);

        assertThat(pending)
                .extracting(Notification::getRecipient)
                .contains("pending@example.com");
    }
}
