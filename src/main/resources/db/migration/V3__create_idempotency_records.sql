CREATE TABLE idempotency_record (
    scope_id VARCHAR(128) NOT NULL,
    operation VARCHAR(64) NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    notification_id BIGINT NOT NULL REFERENCES notification(id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_idempotency_record
        PRIMARY KEY (scope_id, operation, idempotency_key),
    CONSTRAINT ck_idempotency_key_nonblank
        CHECK (length(btrim(idempotency_key)) > 0),
    CONSTRAINT ck_idempotency_expiry
        CHECK (expires_at > created_at)
);

CREATE INDEX idx_idempotency_record_expires_at
    ON idempotency_record (expires_at);
