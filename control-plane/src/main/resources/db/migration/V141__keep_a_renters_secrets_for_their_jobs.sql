-- A renter's named secrets, given to the jobs that name them (ADR 0088).

-- `sealed` is AES-256-GCM under sessions.secrets.seal-key, bound to the row and its owner. The value is written, given to a
-- job as its StartSession is delivered, and never shown again.
CREATE TABLE sessions.secrets (
    id           uuid        PRIMARY KEY,
    user_id      uuid        NOT NULL,
    name         text        NOT NULL CHECK (name ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    sealed       bytea       NOT NULL,
    created_at   timestamptz NOT NULL,
    set_at       timestamptz NOT NULL,
    last_used_at timestamptz,
    UNIQUE (user_id, name)
);
GRANT SELECT, INSERT, UPDATE, DELETE ON sessions.secrets TO idleo_application;

-- Which of them a session's job gets, by name, and whether as a variable too: never a value. Null for none.
ALTER TABLE sessions.sessions ADD COLUMN secrets jsonb;

-- Whether the laptop's app gives a job its secrets: an older one is never sent a job that needs one.
ALTER TABLE hosts.machines ADD COLUMN takes_secrets boolean NOT NULL DEFAULT false;
