-- Scope reward redemption idempotency keys to each couple so one couple's
-- key cannot collide with or leak another couple's voucher, and index
-- point_transactions(reference_id) for check-off / uncheck ledger lookups.

ALTER TABLE reward_redemptions
    DROP CONSTRAINT IF EXISTS reward_redemptions_idempotency_key_key;

ALTER TABLE reward_redemptions
    ADD CONSTRAINT uq_reward_redemptions_couple_idempotency
        UNIQUE (couple_id, idempotency_key);

CREATE INDEX IF NOT EXISTS idx_point_transactions_reference_id
    ON point_transactions (reference_id)
    WHERE reference_id IS NOT NULL;
