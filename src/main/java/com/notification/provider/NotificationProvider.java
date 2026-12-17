package com.notification.provider;

import com.notification.model.NotificationChannel;

public interface NotificationProvider {
    String providerName();

    boolean supports(NotificationChannel channel);

    ProviderDeliveryResult send(NotificationDeliveryCommand command);
}
