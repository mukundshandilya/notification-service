package com.notification.service;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.exception.NotificationNotFoundException;
import com.notification.model.Notification;
import com.notification.model.NotificationStatus;
import com.notification.repository.NotificationRepository;
import com.notification.outbox.OutboxEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-17T10:00:00Z");

    @Mock
    private NotificationRepository repository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private NotificationRequestHasher requestHasher;

    @Mock
    private OutboxEventRepository outboxEventRepository;

    private NotificationService service;
    private Notification notification;

    @BeforeEach
    void setUp() {
        service = new NotificationService(repository, jdbcTemplate,
                Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC), requestHasher, outboxEventRepository);
        notification = new Notification("user@example.com", "Hello", FIXED_INSTANT, FIXED_INSTANT);
        notification.setId(42L);
    }

    @Test
    void createNotificationPersistsAndReturnsPendingNotificationWithUtcTimestamps() {
        when(repository.saveAndFlush(any(Notification.class))).thenReturn(notification);

        NotificationRequest request = new NotificationRequest();
        request.setRecipient("user@example.com");
        request.setMessage("Hello");

        NotificationResponse response = service.createNotification(request);

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(repository).saveAndFlush(captor.capture());
        verifyNoInteractions(jdbcTemplate, requestHasher);
        verify(outboxEventRepository).enqueueNotificationCreated(any(Notification.class));
        assertThat(captor.getValue().getCreatedAt()).isEqualTo(FIXED_INSTANT);
        assertThat(captor.getValue().getUpdatedAt()).isEqualTo(FIXED_INSTANT);
        assertThat(captor.getValue().getChannel().name()).isEqualTo("EMAIL");
        assertThat(response.getId()).isEqualTo(42L);
        assertThat(response.getStatus()).isEqualTo(NotificationStatus.PENDING);
        assertThat(response.getCreatedAt()).isEqualTo(FIXED_INSTANT);
    }

    @Test
    void rejectsInvalidIdempotencyKeyBeforePersistence() {
        NotificationRequest request = new NotificationRequest();
        request.setRecipient("user@example.com");
        request.setMessage("Hello");

        assertThatThrownBy(() -> service.createNotification(request, "bad key"))
                .isInstanceOf(com.notification.exception.InvalidIdempotencyKeyException.class);
        verifyNoInteractions(repository, jdbcTemplate, requestHasher, outboxEventRepository);
    }
    @Test
    void getNotificationReturnsExistingNotification() {
        when(repository.findById(42L)).thenReturn(Optional.of(notification));

        NotificationResponse response = service.getNotification(42L);

        assertThat(response.getId()).isEqualTo(42L);
        assertThat(response.getRecipient()).isEqualTo("user@example.com");
    }

    @Test
    void getNotificationThrowsWhenRecordDoesNotExist() {
        when(repository.findById(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getNotification(404L))
                .isInstanceOf(NotificationNotFoundException.class);
    }

    @Test
    void getNotificationByStatusReturnsEmptyListWhenNoRecordsMatch() {
        when(repository.findByStatus(NotificationStatus.FAILED)).thenReturn(List.of());

        assertThat(service.getNotificationByStatus(NotificationStatus.FAILED)).isEmpty();
    }
}
