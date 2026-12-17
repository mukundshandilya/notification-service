package com.notification.provider;

import com.notification.model.NotificationChannel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "notification.provider.type", havingValue = "fake", matchIfMissing = true)
public class FakeNotificationProvider implements NotificationProvider {

    private static final Set<NotificationChannel> SUPPORTED_CHANNELS =
            EnumSet.allOf(NotificationChannel.class);

    private final ProviderDeliveryRepository repository;
    private final Clock clock;

    public FakeNotificationProvider(ProviderDeliveryRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Override
    public String providerName() {
        return "FAKE";
    }

    @Override
    public boolean supports(NotificationChannel channel) {
        return SUPPORTED_CHANNELS.contains(channel);
    }

    @Override
    public ProviderDeliveryResult send(NotificationDeliveryCommand command) {
        return repository.recordAccepted(
                providerName(),
                command.idempotencyKey(),
                command.notificationId(),
                "fake-" + UUID.randomUUID(),
                clock.instant());
    }
}
