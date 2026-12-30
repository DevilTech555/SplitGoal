CREATE TABLE couples (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name                    TEXT NOT NULL,
    invite_code             VARCHAR(8) UNIQUE,
    invite_expires_at       TIMESTAMPTZ,
    timezone                TEXT NOT NULL DEFAULT 'UTC',
    couple_xp               INTEGER NOT NULL DEFAULT 0,
    current_streak          INTEGER NOT NULL DEFAULT 0,
    longest_streak          INTEGER NOT NULL DEFAULT 0,
    streak_freezes_available INTEGER NOT NULL DEFAULT 1,
    status                  TEXT NOT NULL DEFAULT 'PENDING'
                            CHECK (status IN ('PENDING', 'ACTIVE', 'ARCHIVED')),
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now()
);
