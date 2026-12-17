CREATE TABLE outbox_event (
    event_id UUID PRIMARY KEY,
    aggregate_type VARCHAR(64) NOT NULL,
    notification_id BIGINT NOT NULL REFERENCES notification(id) ON DELETE CASCADE,
    event_type VARCHAR(100) NOT NULL,
    schema_version SMALLINT NOT NULL,
    payload JSONB NOT NULL,
    correlation_id VARCHAR(64) NOT NULL,
    traceparent VARCHAR(55),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL,
    locked_until TIMESTAMP WITH TIME ZONE,
    lock_token UUID,
    last_error_code VARCHAR(100),
    last_error_detail VARCHAR(1000),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    published_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_outbox_notification_event UNIQUE (notification_id, event_type),
    CONSTRAINT ck_outbox_event_schema_version CHECK (schema_version > 0),
    CONSTRAINT ck_outbox_event_status
        CHECK (status IN ('PENDING', 'IN_PROGRESS', 'PUBLISHED')),
    CONSTRAINT ck_outbox_event_attempt_count CHECK (attempt_count >= 0),
    CONSTRAINT ck_outbox_event_published
        CHECK (status <> 'PUBLISHED' OR published_at IS NOT NULL),
    CONSTRAINT ck_outbox_event_lease
        CHECK (
            (status = 'IN_PROGRESS' AND locked_until IS NOT NULL AND lock_token IS NOT NULL)
            OR
            (status <> 'IN_PROGRESS' AND locked_until IS NULL AND lock_token IS NULL)
        )
);

CREATE INDEX idx_outbox_event_ready
    ON outbox_event (status, available_at, created_at);

CREATE INDEX idx_outbox_event_lease
    ON outbox_event (locked_until)
    WHERE status = 'IN_PROGRESS';
