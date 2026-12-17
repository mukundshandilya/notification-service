package com.notification.worker;

import com.notification.model.NotificationChannel;
import com.notification.model.NotificationStatus;
import com.notification.provider.NotificationProvider;
import com.notification.provider.PermanentProviderException;
import com.notification.provider.ProviderDeliveryResult;
import com.notification.provider.TransientProviderException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationDeliveryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    @Mock
    private NotificationDeliveryRepository repository;

    @Mock
    private NotificationProvider provider;

    @Mock
    private NotificationDeadLetterService deadLetterService;

    private NotificationDeliveryService service;
    private ClaimedNotification claimed;

    @BeforeEach
    void setUp() {
        RetryPolicy retryPolicy = new RetryPolicy(3, 1_000, 30_000, true, () -> 0.5);
        service = new NotificationDeliveryService(
                repository, List.of(provider), Clock.fixed(NOW, ZoneOffset.UTC),
                retryPolicy, deadLetterService);
        claimed = new ClaimedNotification(
                42L, "user@example.com", "Hello", NotificationChannel.EMAIL, 1, UUID.randomUUID());
    }

    @Test
    void persistsSentOutcomeAfterProviderAcceptance() {
        stubClaim();
        when(provider.supports(NotificationChannel.EMAIL)).thenReturn(true);
        when(provider.send(any())).thenReturn(
                new ProviderDeliveryResult("FAKE", "provider-123", NOW));
        when(repository.markSent(42L, claimed.lockToken(), "provider-123", NOW)).thenReturn(true);

        DeliveryProcessingResult result = service.processNotification(42L);

        assertThat(result.disposition()).isEqualTo(DeliveryDisposition.SENT);
        verify(repository).markSent(42L, claimed.lockToken(), "provider-123", NOW);
    }

    @Test
    void transientProviderFailureSchedulesRetry() {
        stubClaim();
        when(provider.supports(NotificationChannel.EMAIL)).thenReturn(true);
        when(provider.send(any())).thenThrow(
                new TransientProviderException("TEMPORARY_UNAVAILABLE", "Provider temporarily unavailable"));
        when(repository.markRetryScheduled(
                eq(42L), eq(claimed.lockToken()), eq(NOW.plusMillis(1_000)),
                eq("TEMPORARY_UNAVAILABLE"), eq("Provider temporarily unavailable"), eq(NOW)))
                .thenReturn(true);

        DeliveryProcessingResult result = service.processNotification(42L);

        assertThat(result.disposition()).isEqualTo(DeliveryDisposition.RETRY_SCHEDULED);
        assertThat(result.visibilityDelaySeconds()).isEqualTo(1);
    }

    @Test
    void permanentProviderFailureMarksNotificationFailed() {
        stubClaim();
        when(provider.supports(NotificationChannel.EMAIL)).thenReturn(true);
        when(provider.send(any())).thenThrow(
                new PermanentProviderException("INVALID_RECIPIENT", "Recipient was rejected"));
        when(repository.markFailed(
                42L, claimed.lockToken(), "INVALID_RECIPIENT", "Recipient was rejected", NOW))
                .thenReturn(true);

        DeliveryProcessingResult result = service.processNotification(42L);

        assertThat(result.disposition()).isEqualTo(DeliveryDisposition.FAILED);
    }

    private void stubClaim() {
        when(repository.claim(eq(42L), eq(NOW), any())).thenReturn(Optional.of(claimed));
    }

    @Test
    void transientFailureAtMaxAttemptsMovesNotificationToDeadLettered() {
        ClaimedNotification finalAttempt = new ClaimedNotification(
                42L, "user@example.com", "Hello", NotificationChannel.EMAIL, 3, UUID.randomUUID());
        when(repository.claim(eq(42L), eq(NOW), any())).thenReturn(Optional.of(finalAttempt));
        when(provider.supports(NotificationChannel.EMAIL)).thenReturn(true);
        when(provider.send(any())).thenThrow(
                new TransientProviderException("TEMPORARY_UNAVAILABLE", "Provider remains unavailable"));
        when(deadLetterService.markDeadLettered(
                42L, finalAttempt.lockToken(), 3, "RETRY_EXHAUSTED",
                "Retry limit reached; last provider failure TEMPORARY_UNAVAILABLE: Provider remains unavailable", NOW))
                .thenReturn(true);

        DeliveryProcessingResult result = service.processNotification(42L);

        assertThat(result.disposition()).isEqualTo(DeliveryDisposition.DEAD_LETTERED);
        verify(repository, never()).markRetryScheduled(
                anyLong(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void duplicateForAlreadySentNotificationIsTerminal() {
        when(repository.claim(eq(42L), eq(NOW), any())).thenReturn(Optional.empty());
        when(repository.findState(42L)).thenReturn(Optional.of(
                new NotificationProcessingState(NotificationStatus.SENT, null, null)));

        DeliveryProcessingResult result = service.processNotification(42L);

        assertThat(result.disposition()).isEqualTo(DeliveryDisposition.ALREADY_TERMINAL);
        verifyNoInteractions(provider);
    }

    @Test
    void duplicateDuringActiveLeaseIsDeferred() {
        when(repository.claim(eq(42L), eq(NOW), any())).thenReturn(Optional.empty());
        when(repository.findState(42L)).thenReturn(Optional.of(
                new NotificationProcessingState(
                        NotificationStatus.PROCESSING, null, NOW.plusSeconds(45))));

        DeliveryProcessingResult result = service.processNotification(42L);

        assertThat(result.disposition()).isEqualTo(DeliveryDisposition.ACTIVE_LEASE);
        assertThat(result.visibilityDelaySeconds()).isEqualTo(45);
        verifyNoInteractions(provider);
    }
}
