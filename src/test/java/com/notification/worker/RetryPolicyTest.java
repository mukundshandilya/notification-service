package com.notification.worker;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RetryPolicyTest {

    @Test
    void calculatesCappedExponentialBackoff() {
        RetryPolicy policy = new RetryPolicy(4, 1_000, 5_000, false, () -> 0.5);

        assertThat(policy.delayForAttempt(1).toMillis()).isEqualTo(1_000);
        assertThat(policy.delayForAttempt(2).toMillis()).isEqualTo(2_000);
        assertThat(policy.delayForAttempt(3).toMillis()).isEqualTo(4_000);
        assertThat(policy.delayForAttempt(4).toMillis()).isEqualTo(5_000);
        assertThat(policy.isExhausted(4)).isTrue();
        assertThat(policy.isExhausted(3)).isFalse();
    }

    @Test
    void appliesBoundedJitterToRetryDelay() {
        RetryPolicy lowJitter = new RetryPolicy(3, 1_000, 30_000, true, () -> 0.0);
        RetryPolicy highJitter = new RetryPolicy(3, 1_000, 30_000, true, () -> 0.999);

        assertThat(lowJitter.delayForAttempt(1).toMillis()).isEqualTo(500);
        assertThat(highJitter.delayForAttempt(1).toMillis()).isEqualTo(1_499);
    }

    @Test
    void rejectsInvalidRetryLimits() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new RetryPolicy(0, 1_000, 30_000, false, () -> 0.5))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
