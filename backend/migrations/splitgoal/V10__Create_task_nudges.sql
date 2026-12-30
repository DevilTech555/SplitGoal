-- REQ-008: "1 per 4 hours per task" has no persisted source otherwise, so the
-- rate limit lives here and is checked inside the nudge transaction. This is why
-- the common crate carries no Redis rate limiter.
CREATE TABLE task_nudges (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    instance_id UUID NOT NULL REFERENCES task_instances(id) ON DELETE CASCADE,
    couple_id   UUID NOT NULL REFERENCES couples(id) ON DELETE CASCADE,
    nudged_by   UUID NOT NULL REFERENCES users(id),
    nudged_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_nudges_instance_time ON task_nudges(instance_id, nudged_at DESC);
