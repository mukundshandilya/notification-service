package com.notification;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AppTest {

    @Test
    void applicationArtifactHasExpectedName() {
        assertThat(NotificationApplication.class.getSimpleName())
                .isEqualTo("NotificationApplication");
    }
}
