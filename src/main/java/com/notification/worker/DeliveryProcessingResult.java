package com.notification.worker;

public record DeliveryProcessingResult(
        DeliveryDisposition disposition,
        long visibilityDelaySeconds) {
}
