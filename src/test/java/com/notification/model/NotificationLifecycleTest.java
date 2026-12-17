package com.notification.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationLifecycleTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    @Test
    void allowsExpectedDeliveryAndRetryTransitions() {
        Notification notification = new Notification("user@example.com", "Hello", NOW, NOW);

        notification.transitionTo(NotificationStatus.QUEUED, NOW);
        notification.transitionTo(NotificationStatus.PROCESSING, NOW);
        notification.transitionTo(NotificationStatus.RETRY_SCHEDULED, NOW);
        notification.setNextAttemptAt(NOW.plusSeconds(60));
        notification.transitionTo(NotificationStatus.QUEUED, NOW.plusSeconds(60));
        notification.transitionTo(NotificationStatus.PROCESSING, NOW.plusSeconds(60));
        notification.transitionTo(NotificationStatus.SENT, NOW.plusSeconds(61));

        assertThat(notification.getStatus()).isEqualTo(NotificationStatus.SENT);
        assertThat(notification.getSentAt()).isEqualTo(NOW.plusSeconds(61));
        assertThat(notification.getNextAttemptAt()).isNull();
    }

    @Test
    void rejectsTransitionsOutOfTerminalStates() {
        Notification notification = new Notification("user@example.com", "Hello", NOW, NOW);
        notification.transitionTo(NotificationStatus.FAILED, NOW);

        assertThatThrownBy(() -> notification.transitionTo(NotificationStatus.QUEUED, NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FAILED -> QUEUED");
    }

    @Test
    void rejectsSkippingProcessingFromPending() {
        Notification notification = new Notification("user@example.com", "Hello", NOW, NOW);

        assertThatThrownBy(() -> notification.transitionTo(NotificationStatus.SENT, NOW))
                .isInstanceOf(IllegalStateException.class);
    }
}
