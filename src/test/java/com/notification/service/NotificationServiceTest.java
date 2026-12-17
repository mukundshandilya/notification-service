package com.notification.service;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.dto.PageResponse;
import com.notification.exception.NotificationNotFoundException;
import com.notification.model.Notification;
import com.notification.model.NotificationStatus;
import com.notification.repository.NotificationRepository;
import com.notification.security.TenantContext;
import com.notification.outbox.OutboxEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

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

    @Mock
    private TenantContext tenantContext;

    @Mock
    private TenantRateLimiter tenantRateLimiter;

    @Mock
    private TenantQuotaService tenantQuotaService;

    private static final UUID TENANT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private NotificationService service;
    private Notification notification;

    @BeforeEach
    void setUp() {
        service = new NotificationService(repository, jdbcTemplate,
                Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC), requestHasher, outboxEventRepository,
                tenantContext, tenantRateLimiter, tenantQuotaService);
        notification = new Notification("user@example.com", "Hello", FIXED_INSTANT, FIXED_INSTANT);
        notification.setId(42L);
    }

    @Test
    void createNotificationPersistsAndReturnsPendingNotificationWithUtcTimestamps() {
        when(tenantContext.currentTenantId()).thenReturn(TENANT_ID);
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
        when(tenantContext.currentTenantId()).thenReturn(TENANT_ID);
        when(repository.findByIdAndTenantId(42L, TENANT_ID)).thenReturn(Optional.of(notification));

        NotificationResponse response = service.getNotification(42L);

        assertThat(response.getId()).isEqualTo(42L);
        assertThat(response.getStatus()).isEqualTo(NotificationStatus.PENDING);
    }

    @Test
    void getNotificationThrowsWhenRecordDoesNotExist() {
        when(tenantContext.currentTenantId()).thenReturn(TENANT_ID);
        when(repository.findByIdAndTenantId(404L, TENANT_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getNotification(404L))
                .isInstanceOf(NotificationNotFoundException.class);
    }

    @Test
    void getNotificationByStatusReturnsEmptyPageWhenNoRecordsMatch() {
        when(tenantContext.currentTenantId()).thenReturn(TENANT_ID);
        when(repository.findByStatusAndTenantId(eq(NotificationStatus.FAILED), eq(TENANT_ID), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        PageResponse<NotificationResponse> response =
                service.getNotificationByStatus(NotificationStatus.FAILED, 0, 20);

        assertThat(response.content()).isEmpty();
        assertThat(response.page()).isZero();
        assertThat(response.size()).isEqualTo(20);
        assertThat(response.totalElements()).isZero();
        assertThat(response.totalPages()).isZero();
        assertThat(response.first()).isTrue();
        assertThat(response.last()).isTrue();
    }

    @Test
    void statusPageUsesDeterministicCreatedAtAndIdDescendingOrder() {
        when(tenantContext.currentTenantId()).thenReturn(TENANT_ID);
        Notification olderId = new Notification("one@example.com", "One", FIXED_INSTANT, FIXED_INSTANT);
        olderId.setId(10L);
        Notification newerId = new Notification("two@example.com", "Two", FIXED_INSTANT, FIXED_INSTANT);
        newerId.setId(11L);
        Pageable expectedPageable = PageRequest.of(0, 2,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        when(repository.findByStatusAndTenantId(NotificationStatus.PENDING, TENANT_ID, expectedPageable))
                .thenReturn(new PageImpl<>(List.of(newerId, olderId), expectedPageable, 2));

        PageResponse<NotificationResponse> response =
                service.getNotificationByStatus(NotificationStatus.PENDING, 0, 2);

        assertThat(response.content()).extracting(NotificationResponse::getId)
                .containsExactly(11L, 10L);
        assertThat(response.totalElements()).isEqualTo(2);
        assertThat(response.totalPages()).isEqualTo(1);
    }

    @Test
    void statusPageRejectsInvalidBounds() {
        assertThatThrownBy(() -> service.getNotificationByStatus(NotificationStatus.PENDING, -1, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.getNotificationByStatus(NotificationStatus.PENDING, 0, 101))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
