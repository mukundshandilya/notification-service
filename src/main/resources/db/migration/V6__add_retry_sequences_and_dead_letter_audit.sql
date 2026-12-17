ALTER TABLE outbox_event
    DROP CONSTRAINT uq_outbox_notification_event;

ALTER TABLE outbox_event
    ADD COLUMN event_sequence INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_outbox_event_sequence CHECK (event_sequence >= 0),
    ADD CONSTRAINT uq_outbox_notification_event_sequence
        UNIQUE (notification_id, event_type, event_sequence);

CREATE TABLE dead_letter_record (
    id UUID PRIMARY KEY,
    sqs_message_id VARCHAR(128) NOT NULL,
    event_id UUID,
    notification_id BIGINT REFERENCES notification(id) ON DELETE SET NULL,
    receive_count INTEGER NOT NULL,
    correlation_id VARCHAR(64),
    failure_code VARCHAR(100) NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    raw_payload TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_received_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resolved_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_dead_letter_sqs_message UNIQUE (sqs_message_id),
    CONSTRAINT ck_dead_letter_receive_count CHECK (receive_count >= 1),
    CONSTRAINT ck_dead_letter_status
        CHECK (status IN ('OPEN', 'REPLAYING', 'REPLAYED', 'DISCARDED'))
);

CREATE INDEX idx_dead_letter_open
    ON dead_letter_record (status, created_at);

CREATE TABLE dead_letter_audit (
    id UUID PRIMARY KEY,
    dead_letter_id UUID NOT NULL REFERENCES dead_letter_record(id),
    action VARCHAR(16) NOT NULL,
    operator_id VARCHAR(128) NOT NULL,
    ticket_reference VARCHAR(128) NOT NULL,
    target_queue_url VARCHAR(1024),
    result VARCHAR(16) NOT NULL,
    failure_code VARCHAR(100),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    completed_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT ck_dead_letter_audit_action CHECK (action IN ('REPLAY', 'DISCARD')),
    CONSTRAINT ck_dead_letter_audit_result CHECK (result IN ('REQUESTED', 'SUCCESS', 'FAILED'))
);

CREATE INDEX idx_dead_letter_audit_record
    ON dead_letter_audit (dead_letter_id, created_at);
