package com.notification.model;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public enum NotificationStatus {
    PENDING,
    QUEUED,
    PROCESSING,
    SENT,
    RETRY_SCHEDULED,
    FAILED,
    DEAD_LETTERED;

    private static final Map<NotificationStatus, Set<NotificationStatus>> TRANSITIONS = Map.of(
            PENDING, EnumSet.of(QUEUED, PROCESSING, FAILED, DEAD_LETTERED),
            QUEUED, EnumSet.of(PROCESSING, FAILED, DEAD_LETTERED),
            PROCESSING, EnumSet.of(SENT, RETRY_SCHEDULED, FAILED, DEAD_LETTERED),
            RETRY_SCHEDULED, EnumSet.of(QUEUED, PROCESSING, FAILED, DEAD_LETTERED),
            SENT, EnumSet.noneOf(NotificationStatus.class),
            FAILED, EnumSet.noneOf(NotificationStatus.class),
            DEAD_LETTERED, EnumSet.noneOf(NotificationStatus.class)
    );

    public boolean canTransitionTo(NotificationStatus target) {
        return TRANSITIONS.get(this).contains(target);
    }
}
