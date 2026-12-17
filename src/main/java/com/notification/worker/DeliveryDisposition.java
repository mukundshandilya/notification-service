package com.notification.worker;

public enum DeliveryDisposition {
    SENT,
    FAILED,
    DEAD_LETTERED,
    RETRY_SCHEDULED,
    ALREADY_TERMINAL,
    ACTIVE_LEASE,
    NOT_READY,
    NOT_FOUND
}
