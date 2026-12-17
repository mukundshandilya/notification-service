package com.notification.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "notification")
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(nullable = true, length = 320)
    private String recipient;

    @Column(nullable = true, length = 500)
    private String message;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private NotificationStatus status = NotificationStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private NotificationChannel channel = NotificationChannel.EMAIL;

    @Column(nullable = false)
    private int attemptCount;

    private Instant nextAttemptAt;

    @Column(length = 100)
    private String lastErrorCode;

    @Column(length = 1000)
    private String lastErrorDetail;

    private Instant sentAt;

    @Column(name = "payload_purged_at")
    private Instant payloadPurgedAt;

    private Instant deliveryLeaseUntil;

    private UUID deliveryLockToken;

    @Column(length = 255)
    private String providerMessageId;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected Notification() {
    }

    public Notification(String recipient, String message, Instant createdAt, Instant updatedAt) {
        this(recipient, message, NotificationChannel.EMAIL,
                UUID.fromString("00000000-0000-0000-0000-000000000001"), createdAt, updatedAt);
    }

    public Notification(
            String recipient,
            String message,
            NotificationChannel channel,
            Instant createdAt,
            Instant updatedAt) {
        this(recipient, message, channel,
                UUID.fromString("00000000-0000-0000-0000-000000000001"), createdAt, updatedAt);
    }

    public Notification(
            String recipient,
            String message,
            NotificationChannel channel,
            UUID tenantId,
            Instant createdAt,
            Instant updatedAt) {
        this.tenantId = tenantId;
        this.recipient = recipient;
        this.message = message;
        this.channel = channel == null ? NotificationChannel.EMAIL : channel;
        this.status = NotificationStatus.PENDING;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.attemptCount = 0;
    }

    public void transitionTo(NotificationStatus target, Instant occurredAt) {
        if (target == null || !status.canTransitionTo(target)) {
            throw new IllegalStateException("Invalid notification transition: " + status + " -> " + target);
        }
        this.status = target;
        this.updatedAt = occurredAt;
        if (target == NotificationStatus.SENT) {
            this.sentAt = occurredAt;
            this.nextAttemptAt = null;
        } else if (target != NotificationStatus.RETRY_SCHEDULED) {
            this.nextAttemptAt = null;
        }
    }

    public Long getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public void setId(Long id) { this.id = id; }
    public String getRecipient() { return recipient; }
    public void setRecipient(String recipient) { this.recipient = recipient; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public NotificationStatus getStatus() { return status; }
    public NotificationChannel getChannel() { return channel; }
    public void setChannel(NotificationChannel channel) { this.channel = channel; }
    public int getAttemptCount() { return attemptCount; }
    public void incrementAttemptCount() { this.attemptCount++; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(Instant nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }
    public String getLastErrorCode() { return lastErrorCode; }
    public void setLastErrorCode(String lastErrorCode) { this.lastErrorCode = lastErrorCode; }
    public String getLastErrorDetail() { return lastErrorDetail; }
    public void setLastErrorDetail(String lastErrorDetail) {
        this.lastErrorDetail = lastErrorDetail == null ? null
                : lastErrorDetail.substring(0, Math.min(lastErrorDetail.length(), 1000));
    }
    public Instant getSentAt() { return sentAt; }
    public Instant getPayloadPurgedAt() { return payloadPurgedAt; }
    public Instant getDeliveryLeaseUntil() { return deliveryLeaseUntil; }
    public UUID getDeliveryLockToken() { return deliveryLockToken; }
    public String getProviderMessageId() { return providerMessageId; }
    public void setProviderMessageId(String providerMessageId) { this.providerMessageId = providerMessageId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
