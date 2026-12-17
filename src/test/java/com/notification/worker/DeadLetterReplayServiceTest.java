package com.notification.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeadLetterReplayServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private static final UUID RECORD_ID = UUID.randomUUID();
    private static final UUID LOCK_TOKEN = UUID.randomUUID();
    private static final UUID AUDIT_ID = UUID.randomUUID();

    @Mock
    private DeadLetterRepository repository;

    @Mock
    private NotificationDeliveryRepository notificationRepository;

    @Mock
    private SqsClient sqsClient;

    private DeadLetterReplayService service;

    @BeforeEach
    void setUp() {
        service = new DeadLetterReplayService(
                repository, notificationRepository, sqsClient, new ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void replayRequiresOperatorAndTicketReference() {
        assertThatThrownBy(() -> service.replay(RECORD_ID, " ", "INC-123", "https://sqs/queue"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("operatorId");
        verifyNoInteractions(repository, notificationRepository, sqsClient);
    }

    @Test
    void resetsNotificationBeforeReplayingOriginalPayload() {
        String payload = "{\"eventType\":\"notification.created\",\"notificationId\":42}";
        when(repository.claimForReplay(eq(RECORD_ID), eq(NOW), any()))
                .thenReturn(new DeadLetterReplayRecord(RECORD_ID, 42L, payload, LOCK_TOKEN));
        when(repository.createReplayAudit(
                RECORD_ID, "operator-1", "INC-123", "https://sqs/queue", NOW)).thenReturn(AUDIT_ID);
        when(notificationRepository.resetDeadLetteredForReplay(42L, NOW)).thenReturn(true);
        when(repository.completeReplay(RECORD_ID, LOCK_TOKEN, AUDIT_ID, NOW)).thenReturn(true);

        service.replay(RECORD_ID, "operator-1", "INC-123", "https://sqs/queue");

        var order = inOrder(notificationRepository, sqsClient, repository);
        order.verify(notificationRepository).resetDeadLetteredForReplay(42L, NOW);
        order.verify(sqsClient).sendMessage(any(SendMessageRequest.class));
        order.verify(repository).completeReplay(RECORD_ID, LOCK_TOKEN, AUDIT_ID, NOW);
        verify(sqsClient).sendMessage(argThat(request ->
                request.queueUrl().equals("https://sqs/queue")
                        && request.messageBody().equals(payload)));
    }

    @Test
    void failedSendRestoresDeadLetteredStateAndMarksAuditFailed() {
        when(repository.claimForReplay(eq(RECORD_ID), eq(NOW), any()))
                .thenReturn(new DeadLetterReplayRecord(RECORD_ID, 42L, "{}", LOCK_TOKEN));
        when(repository.createReplayAudit(
                RECORD_ID, "operator-1", "INC-123", "https://sqs/queue", NOW)).thenReturn(AUDIT_ID);
        when(notificationRepository.resetDeadLetteredForReplay(42L, NOW)).thenReturn(true);
        when(sqsClient.sendMessage(any(SendMessageRequest.class)))
                .thenThrow(new IllegalStateException("queue unavailable"));

        assertThatThrownBy(() -> service.replay(RECORD_ID, "operator-1", "INC-123", "https://sqs/queue"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("audit record was retained");

        verify(repository).restoreDeadLetteredAfterReplayFailure(42L, NOW);
        verify(repository).failReplay(
                RECORD_ID, LOCK_TOKEN, AUDIT_ID, "IllegalStateException", NOW);
    }

    @Test
    void refusesReplayWhenNotificationIsNoLongerDeadLettered() {
        when(repository.claimForReplay(eq(RECORD_ID), eq(NOW), any()))
                .thenReturn(new DeadLetterReplayRecord(RECORD_ID, 42L, "{}", LOCK_TOKEN));
        when(repository.createReplayAudit(
                RECORD_ID, "operator-1", "INC-123", "https://sqs/queue", NOW)).thenReturn(AUDIT_ID);
        when(notificationRepository.resetDeadLetteredForReplay(42L, NOW)).thenReturn(false);

        assertThatThrownBy(() -> service.replay(RECORD_ID, "operator-1", "INC-123", "https://sqs/queue"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not dead-lettered");

        verify(sqsClient, never()).sendMessage(any(SendMessageRequest.class));
        verify(repository).failReplay(
                RECORD_ID, LOCK_TOKEN, AUDIT_ID, "IllegalStateException", NOW);
        verify(repository, never()).restoreDeadLetteredAfterReplayFailure(any(), any());
    }

    @Test
    void preventsConcurrentReplayOfSameRecord() {
        when(repository.claimForReplay(eq(RECORD_ID), eq(NOW), any())).thenReturn(null);

        assertThatThrownBy(() -> service.replay(RECORD_ID, "operator-1", "INC-123", "https://sqs/queue"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not open");
        verifyNoInteractions(sqsClient, notificationRepository);
    }
}
