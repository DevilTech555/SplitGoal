-- users: SplitGoal's projection of an auth_service identity.
-- `id` is the auth token's `sub` verbatim, NOT a generated primary key (CON-001:
-- SplitGoal never issues or stores credentials of its own).
CREATE TABLE users (
    id          UUID PRIMARY KEY,
    display_name TEXT NOT NULL,
    avatar_url  TEXT,
    push_token  TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
