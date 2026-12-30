CREATE TABLE task_completions (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    instance_id      UUID NOT NULL REFERENCES task_instances(id) ON DELETE CASCADE,
    user_id          UUID NOT NULL REFERENCES users(id),
    proof_note       TEXT,
    proof_image_url  TEXT,
    completed_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- CON-004: check-off is idempotent at the schema level. A retry after a
    -- dropped response hits this constraint instead of paying twice.
    UNIQUE (instance_id, user_id)
);

CREATE INDEX idx_completions_user ON task_completions(user_id, completed_at DESC);
