DROP INDEX IF EXISTS idx_point_transactions_reference_id;

ALTER TABLE reward_redemptions
    DROP CONSTRAINT IF EXISTS uq_reward_redemptions_couple_idempotency;

ALTER TABLE reward_redemptions
    ADD CONSTRAINT reward_redemptions_idempotency_key_key
        UNIQUE (idempotency_key);
