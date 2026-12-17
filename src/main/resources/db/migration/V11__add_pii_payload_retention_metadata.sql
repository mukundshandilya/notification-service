ALTER TABLE notification
    ALTER COLUMN recipient DROP NOT NULL,
    ALTER COLUMN message DROP NOT NULL,
    ADD COLUMN payload_purged_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE dead_letter_record
    ALTER COLUMN raw_payload DROP NOT NULL,
    ADD COLUMN payload_purged_at TIMESTAMP WITH TIME ZONE;

CREATE INDEX idx_notification_terminal_payload_retention
    ON notification (status, created_at)
    WHERE payload_purged_at IS NULL;

CREATE INDEX idx_dead_letter_replayed_payload_retention
    ON dead_letter_record (status, created_at)
    WHERE raw_payload IS NOT NULL;
