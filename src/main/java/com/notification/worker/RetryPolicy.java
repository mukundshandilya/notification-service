package com.notification.worker;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

@Component
public class RetryPolicy {

    private final int maxAttempts;
    private final long baseDelayMillis;
    private final long maxDelayMillis;
    private final boolean jitterEnabled;
    private final DoubleSupplier random;

    public RetryPolicy(
            @Value("${notification.retry.max-attempts:3}") int maxAttempts,
            @Value("${notification.retry.base-delay-ms:1000}") long baseDelayMillis,
            @Value("${notification.retry.max-delay-ms:30000}") long maxDelayMillis,
            @Value("${notification.retry.jitter-enabled:true}") boolean jitterEnabled) {
        this(maxAttempts, baseDelayMillis, maxDelayMillis, jitterEnabled,
                () -> ThreadLocalRandom.current().nextDouble());
    }

    RetryPolicy(
            int maxAttempts,
            long baseDelayMillis,
            long maxDelayMillis,
            boolean jitterEnabled,
            DoubleSupplier random) {
        if (maxAttempts < 1 || baseDelayMillis < 1 || maxDelayMillis < baseDelayMillis) {
            throw new IllegalArgumentException("Retry policy limits must be positive and max delay >= base delay");
        }
        this.maxAttempts = maxAttempts;
        this.baseDelayMillis = baseDelayMillis;
        this.maxDelayMillis = maxDelayMillis;
        this.jitterEnabled = jitterEnabled;
        this.random = random;
    }

    public boolean isExhausted(int attemptCount) {
        return attemptCount >= maxAttempts;
    }

    public Duration delayForAttempt(int attemptCount) {
        int shift = Math.min(Math.max(attemptCount - 1, 0), 30);
        long exponential = Math.min(baseDelayMillis * (1L << shift), maxDelayMillis);
        double multiplier = jitterEnabled ? 0.5 + random.getAsDouble() : 1.0;
        long jittered = Math.max(1, Math.round(exponential * multiplier));
        return Duration.ofMillis(Math.min(jittered, maxDelayMillis));
    }

    public int maxAttempts() {
        return maxAttempts;
    }
}
