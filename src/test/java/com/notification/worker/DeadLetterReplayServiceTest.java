package com.notification.worker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;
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
        verifyNoInteractions(repository, sqsClient);
    }

    @Test
    void recordsAuditAndReplaysOriginalPayload() {
        when(repository.claimForReplay(eq(RECORD_ID), eq(NOW), any()))
                .thenReturn(new DeadLetterReplayRecord(RECORD_ID, "{\"eventType\":\"notification.created\"}", LOCK_TOKEN));
        when(repository.createReplayAudit(
                RECORD_ID, "operator-1", "INC-123", "https://sqs/queue", NOW)).thenReturn(AUDIT_ID);
        when(notificationRepository.resetDeadLetteredForReplay(42L, NOW)).thenReturn(true);
        when(repository.completeReplay(RECORD_ID, LOCK_TOKEN, AUDIT_ID, NOW)).thenReturn(true);

        service.replay(RECORD_ID, "operator-1", "INC-123", "https://sqs/queue");

        ArgumentCaptor<SendMessageRequest> requestCaptor = ArgumentCaptor.forClass(SendMessageRequest.class);
        verify(sqsClient).sendMessage(requestCaptor.capture());
        assertThat(requestCaptor.getValue().queueUrl()).isEqualTo("https://sqs/queue");
        assertThat(requestCaptor.getValue().messageBody()).contains("notification.created");
        verify(notificationRepository).resetDeadLetteredForReplay(42L, NOW);
        verify(repository).completeReplay(RECORD_ID, LOCK_TOKEN, AUDIT_ID, NOW);
    }

    @Test
    void failedSendReopensRecordAndMarksAuditFailed() {
        when(repository.claimForReplay(eq(RECORD_ID), eq(NOW), any()))
                .thenReturn(new DeadLetterReplayRecord(RECORD_ID, 42L, "{}", LOCK_TOKEN));
        when(repository.createReplayAudit(
                RECORD_ID, "operator-1", "INC-123", "https://sqs/queue", NOW)).thenReturn(AUDIT_ID);
        when(repository.resetDeadLetteredForReplay(42L, NOW)).thenReturn(true);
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
    void preventsConcurrentReplayOfSameRecord() {
        when(repository.claimForReplay(eq(RECORD_ID), eq(NOW), any())).thenReturn(null);

        assertThatThrownBy(() -> service.replay(RECORD_ID, "operator-1", "INC-123", "https://sqs/queue"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not open");
        verifyNoInteractions(sqsClient);
    }
}
