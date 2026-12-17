package com.notification.worker;

public enum DeliveryDisposition {
    SENT,
    FAILED,
    ALREADY_TERMINAL,
    ACTIVE_LEASE,
    NOT_READY,
    NOT_FOUND
}
