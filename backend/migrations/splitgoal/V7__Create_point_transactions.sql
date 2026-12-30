-- CON-002: the immutable ledger. `couple_members.points_balance` is a cache of
-- SUM(point_transactions.delta); it is only ever moved in the same transaction
-- that appends the row here.
CREATE TABLE point_transactions (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    couple_id    UUID NOT NULL REFERENCES couples(id) ON DELETE CASCADE,
    user_id      UUID NOT NULL REFERENCES users(id),
    delta        INTEGER NOT NULL,
    reason       TEXT NOT NULL
                 CHECK (reason IN ('SOLO_TASK', 'DUO_TASK', 'STREAK_BONUS', 'REWARD_REDEEM', 'STREAK_FREEZE')),
    reference_id UUID,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_transactions_user ON point_transactions(user_id, created_at DESC);
CREATE INDEX idx_transactions_couple ON point_transactions(couple_id, created_at DESC);
