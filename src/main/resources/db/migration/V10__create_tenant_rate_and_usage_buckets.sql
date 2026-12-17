CREATE TABLE tenant_rate_limit_bucket (
    tenant_id UUID NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
    window_start TIMESTAMP WITH TIME ZONE NOT NULL,
    request_count INTEGER NOT NULL DEFAULT 0,
    CONSTRAINT pk_tenant_rate_limit_bucket PRIMARY KEY (tenant_id, window_start),
    CONSTRAINT ck_tenant_rate_limit_request_count CHECK (request_count >= 0)
);

CREATE INDEX idx_tenant_rate_limit_window
    ON tenant_rate_limit_bucket (window_start);

CREATE TABLE tenant_usage_daily (
    tenant_id UUID NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
    usage_date DATE NOT NULL,
    notification_count INTEGER NOT NULL DEFAULT 0,
    CONSTRAINT pk_tenant_usage_daily PRIMARY KEY (tenant_id, usage_date),
    CONSTRAINT ck_tenant_usage_notification_count CHECK (notification_count >= 0)
);

CREATE INDEX idx_tenant_usage_date
    ON tenant_usage_daily (usage_date);
