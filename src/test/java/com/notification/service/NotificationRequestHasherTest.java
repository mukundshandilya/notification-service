package com.notification.service;

import com.notification.dto.NotificationRequest;
import com.notification.model.NotificationChannel;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationRequestHasherTest {

    private final NotificationRequestHasher hasher = new NotificationRequestHasher();

    @Test
    void sameNormalizedPayloadProducesSameHash() {
        NotificationRequest first = request(" user@example.com ", "Hello", NotificationChannel.EMAIL);
        NotificationRequest second = request("user@example.com", "Hello", NotificationChannel.EMAIL);

        assertThat(hasher.hash(first)).isEqualTo(hasher.hash(second));
    }

    @Test
    void channelRecipientAndMessageArePartOfTheFingerprint() {
        String baseline = hasher.hash(request("user@example.com", "Hello", NotificationChannel.EMAIL));

        assertThat(hasher.hash(request("user@example.com", "Hello", NotificationChannel.SMS)))
                .isNotEqualTo(baseline);
        assertThat(hasher.hash(request("other@example.com", "Hello", NotificationChannel.EMAIL)))
                .isNotEqualTo(baseline);
        assertThat(hasher.hash(request("user@example.com", "Hello!", NotificationChannel.EMAIL)))
                .isNotEqualTo(baseline);
    }

    @Test
    void lengthPrefixingPreventsDelimiterAmbiguity() {
        String first = hasher.hash(request("a|b", "c", NotificationChannel.EMAIL));
        String second = hasher.hash(request("a", "b|c", NotificationChannel.EMAIL));

        assertThat(first).isNotEqualTo(second);
    }

    private NotificationRequest request(String recipient, String message, NotificationChannel channel) {
        NotificationRequest request = new NotificationRequest();
        request.setRecipient(recipient);
        request.setMessage(message);
        request.setChannel(channel);
        return request;
    }
}
