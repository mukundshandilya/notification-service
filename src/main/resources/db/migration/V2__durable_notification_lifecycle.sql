-- Evolve the legacy notification table to the durable lifecycle schema.
ALTER TABLE notification
    ALTER COLUMN recipient TYPE VARCHAR(320),
    ALTER COLUMN message TYPE VARCHAR(500),
    ALTER COLUMN status TYPE VARCHAR(32);

ALTER TABLE notification
    ALTER COLUMN created_at TYPE TIMESTAMP WITH TIME ZONE
        USING created_at AT TIME ZONE 'UTC',
    ALTER COLUMN updated_at TYPE TIMESTAMP WITH TIME ZONE
        USING updated_at AT TIME ZONE 'UTC';

ALTER TABLE notification
    ADD COLUMN channel VARCHAR(16) NOT NULL DEFAULT 'EMAIL',
    ADD COLUMN attempt_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN next_attempt_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN last_error_code VARCHAR(100),
    ADD COLUMN last_error_detail VARCHAR(1000),
    ADD COLUMN sent_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN provider_message_id VARCHAR(255);

UPDATE notification
SET message = COALESCE(message, ''),
    created_at = COALESCE(created_at, CURRENT_TIMESTAMP),
    updated_at = COALESCE(updated_at, created_at, CURRENT_TIMESTAMP);

UPDATE notification
SET sent_at = updated_at
WHERE status = 'SENT' AND sent_at IS NULL;

ALTER TABLE notification
    ALTER COLUMN recipient SET NOT NULL,
    ALTER COLUMN message SET NOT NULL,
    ALTER COLUMN status SET NOT NULL,
    ALTER COLUMN created_at SET NOT NULL,
    ALTER COLUMN updated_at SET NOT NULL;

ALTER TABLE notification
    ADD CONSTRAINT ck_notification_status
        CHECK (status IN ('PENDING', 'QUEUED', 'PROCESSING', 'SENT',
                           'RETRY_SCHEDULED', 'FAILED', 'DEAD_LETTERED')),
    ADD CONSTRAINT ck_notification_channel
        CHECK (channel IN ('EMAIL', 'SMS')),
    ADD CONSTRAINT ck_notification_attempt_count
        CHECK (attempt_count >= 0),
    ADD CONSTRAINT ck_notification_sent_timestamp
        CHECK (status <> 'SENT' OR sent_at IS NOT NULL);

CREATE INDEX idx_notification_status_next_attempt
    ON notification (status, next_attempt_at);

CREATE INDEX idx_notification_created_at
    ON notification (created_at DESC);
