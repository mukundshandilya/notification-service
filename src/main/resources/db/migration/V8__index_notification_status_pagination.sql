CREATE INDEX idx_notification_status_created_id
    ON notification (status, created_at DESC, id DESC);
