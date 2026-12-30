CREATE TABLE rewards (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    couple_id   UUID NOT NULL REFERENCES couples(id) ON DELETE CASCADE,
    created_by  UUID NOT NULL REFERENCES users(id),
    title       TEXT NOT NULL,
    cost_points INTEGER NOT NULL CHECK (cost_points > 0),
    is_active   BOOLEAN NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_rewards_couple ON rewards(couple_id) WHERE is_active;
