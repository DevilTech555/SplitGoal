CREATE TABLE reward_redemptions (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    reward_id     UUID NOT NULL REFERENCES rewards(id) ON DELETE CASCADE,
    couple_id     UUID NOT NULL REFERENCES couples(id) ON DELETE CASCADE,
    redeemed_by   UUID NOT NULL REFERENCES users(id),
    status        TEXT NOT NULL DEFAULT 'PENDING'
                  CHECK (status IN ('PENDING', 'FULFILLED')),
    redeemed_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    fulfilled_at  TIMESTAMPTZ,
    -- CON-004 for redemptions: the client supplies a key so a retried POST cannot
    -- double-spend. UNIQUE is nullable — Postgres permits many NULLs, so only
    -- callers that send a key are covered by it.
    idempotency_key UUID UNIQUE
);

CREATE INDEX idx_redemptions_couple ON reward_redemptions(couple_id, redeemed_at DESC);
