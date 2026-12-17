ALTER TABLE notification
    ADD COLUMN delivery_lease_until TIMESTAMP WITH TIME ZONE,
    ADD COLUMN delivery_lock_token UUID;

CREATE TABLE provider_delivery (
    id UUID PRIMARY KEY,
    provider_name VARCHAR(64) NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL,
    notification_id BIGINT NOT NULL REFERENCES notification(id) ON DELETE CASCADE,
    provider_message_id VARCHAR(255) NOT NULL,
    accepted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_provider_delivery_idempotency
        UNIQUE (provider_name, idempotency_key)
);

CREATE INDEX idx_provider_delivery_notification
    ON provider_delivery (notification_id);
