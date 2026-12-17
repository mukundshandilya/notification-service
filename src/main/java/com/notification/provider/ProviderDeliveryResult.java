package com.notification.provider;

import java.time.Instant;

public record ProviderDeliveryResult(String providerName, String providerMessageId, Instant acceptedAt) {
}
