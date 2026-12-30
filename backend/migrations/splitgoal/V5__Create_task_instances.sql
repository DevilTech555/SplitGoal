CREATE TABLE task_instances (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    template_id     UUID NOT NULL REFERENCES task_templates(id) ON DELETE CASCADE,
    couple_id       UUID NOT NULL REFERENCES couples(id) ON DELETE CASCADE,
    scheduled_date  DATE NOT NULL,
    task_type       TEXT NOT NULL CHECK (task_type IN ('SOLO', 'DUO')),
    status          TEXT NOT NULL DEFAULT 'PENDING'
                    CHECK (status IN ('PENDING', 'PARTIAL', 'COMPLETED', 'SKIPPED')),
    points_awarded  INTEGER NOT NULL DEFAULT 0,
    completed_at    TIMESTAMPTZ,
    -- REQ-004: one instance per template per cycle. This UNIQUE is what makes
    -- the lazy daily materializer (TASK-008) idempotent rather than
    -- append-a-row-every-call, alongside ON CONFLICT DO NOTHING.
    UNIQUE (template_id, scheduled_date)
);

-- REQ-012's performance gate (<50ms monthly summary) rides this index.
CREATE INDEX idx_instances_couple_date ON task_instances(couple_id, scheduled_date);
