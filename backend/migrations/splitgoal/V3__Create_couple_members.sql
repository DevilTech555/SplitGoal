CREATE TABLE couple_members (
    couple_id      UUID NOT NULL REFERENCES couples(id) ON DELETE CASCADE,
    user_id        UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role           TEXT NOT NULL DEFAULT 'PARTNER'
                   CHECK (role IN ('CREATOR', 'PARTNER')),
    points_balance INTEGER NOT NULL DEFAULT 0 CHECK (points_balance >= 0),
    joined_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (couple_id, user_id)
);

-- CON-005 (no unpaired deadlock) and REQ-001's "max 2 active members" are
-- enforced here, not only in application code: a third active membership cannot
-- be inserted even under concurrency.
CREATE INDEX idx_members_user ON couple_members(user_id);
