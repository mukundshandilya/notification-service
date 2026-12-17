CREATE TABLE tenant (
    id UUID PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    requests_per_minute INTEGER NOT NULL DEFAULT 60,
    daily_notification_quota INTEGER NOT NULL DEFAULT 1000,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT ck_tenant_status CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    CONSTRAINT ck_tenant_rate_limit CHECK (requests_per_minute > 0),
    CONSTRAINT ck_tenant_daily_quota CHECK (daily_notification_quota > 0)
);

INSERT INTO tenant (id, name, status, requests_per_minute, daily_notification_quota, created_at, updated_at)
VALUES (
    '00000000-0000-0000-0000-000000000001',
    'Local Development Tenant',
    'ACTIVE',
    60,
    1000,
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP
);

ALTER TABLE notification
    ADD COLUMN tenant_id UUID;

UPDATE notification
SET tenant_id = '00000000-0000-0000-0000-000000000001'
WHERE tenant_id IS NULL;

ALTER TABLE notification
    ALTER COLUMN tenant_id SET NOT NULL,
    ADD CONSTRAINT fk_notification_tenant
        FOREIGN KEY (tenant_id) REFERENCES tenant(id);

CREATE INDEX idx_notification_tenant_status_created_id
    ON notification (tenant_id, status, created_at DESC, id DESC);

ALTER TABLE idempotency_record
    ADD COLUMN tenant_id UUID;

UPDATE idempotency_record
SET tenant_id = '00000000-0000-0000-0000-000000000001'
WHERE tenant_id IS NULL;

ALTER TABLE idempotency_record
    ALTER COLUMN tenant_id SET NOT NULL,
    DROP CONSTRAINT pk_idempotency_record,
    DROP COLUMN scope_id,
    ADD CONSTRAINT fk_idempotency_record_tenant
        FOREIGN KEY (tenant_id) REFERENCES tenant(id),
    ADD CONSTRAINT pk_idempotency_record
        PRIMARY KEY (tenant_id, operation, idempotency_key);

ALTER TABLE outbox_event
    ADD COLUMN tenant_id UUID;

UPDATE outbox_event event
SET tenant_id = notification.tenant_id
FROM notification
WHERE notification.id = event.notification_id;

ALTER TABLE outbox_event
    ALTER COLUMN tenant_id SET NOT NULL,
    ADD CONSTRAINT fk_outbox_event_tenant
        FOREIGN KEY (tenant_id) REFERENCES tenant(id);

CREATE INDEX idx_outbox_event_tenant_ready
    ON outbox_event (tenant_id, status, available_at, created_at);

ALTER TABLE dead_letter_record
    ADD COLUMN tenant_id UUID;

UPDATE dead_letter_record record
SET tenant_id = notification.tenant_id
FROM notification
WHERE notification.id = record.notification_id;

ALTER TABLE dead_letter_record
    ADD CONSTRAINT fk_dead_letter_record_tenant
        FOREIGN KEY (tenant_id) REFERENCES tenant(id);
