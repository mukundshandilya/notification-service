package com.notification.exception;

public class DailyQuotaExceededException extends RuntimeException {

    private final long retryAfterSeconds;

    public DailyQuotaExceededException(long retryAfterSeconds) {
        super("Tenant daily notification quota exceeded");
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
