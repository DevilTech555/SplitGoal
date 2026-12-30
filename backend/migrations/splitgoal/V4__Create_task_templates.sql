CREATE TABLE task_templates (
    id                 UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    couple_id          UUID NOT NULL REFERENCES couples(id) ON DELETE CASCADE,
    created_by         UUID NOT NULL REFERENCES users(id),
    title              TEXT NOT NULL,
    description        TEXT,
    task_type          TEXT NOT NULL CHECK (task_type IN ('SOLO', 'DUO')),
    assignee_mode      TEXT NOT NULL
                       CHECK (assignee_mode IN ('SPECIFIC_USER', 'EITHER', 'BOTH')),
    assigned_user_id   UUID REFERENCES users(id),
    recurrence_type    TEXT NOT NULL CHECK (recurrence_type IN ('DAILY', 'WEEKLY', 'ONE_OFF')),
    recurrence_days    SMALLINT[],
    base_points        INTEGER NOT NULL DEFAULT 10 CHECK (base_points > 0),
    is_active          BOOLEAN NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_templates_couple ON task_templates(couple_id) WHERE is_active;
