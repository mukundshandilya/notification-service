ALTER TABLE dead_letter_record
    ADD COLUMN replay_lock_token UUID,
    ADD COLUMN replay_lease_until TIMESTAMP WITH TIME ZONE;
