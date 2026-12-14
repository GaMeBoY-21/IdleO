-- Messages between renters and hosts (ADR 0078). One thread for each renter and host (the account that owns the
-- laptops), opened by the first session between them that really ran, never by either of them: there are no cold
-- messages. Everyone shows as @username (ADR 0077). Every table here is new, so nothing holds a lock on a table in use.
CREATE SCHEMA IF NOT EXISTS messaging;
GRANT USAGE ON SCHEMA messaging TO idleo_application;

-- active_at: the last message, or the opening while there's none; the lists' order, and what retention counts from.
CREATE TABLE messaging.threads (
    id          uuid        PRIMARY KEY,
    renter_id   uuid        NOT NULL,
    host_id     uuid        NOT NULL,
    opened_at   timestamptz NOT NULL,
    active_at   timestamptz NOT NULL,
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT threads_one_for_each_pair UNIQUE (renter_id, host_id),
    CONSTRAINT threads_between_two_people CHECK (renter_id <> host_id)
);
-- A person's threads, newest first, by keyset: once as the renter and once as the host.
CREATE INDEX threads_of_renter ON messaging.threads (renter_id, active_at DESC, id DESC);
CREATE INDEX threads_of_host ON messaging.threads (host_id, active_at DESC, id DESC);
-- Retention reads the oldest.
CREATE INDEX threads_by_activity ON messaging.threads (active_at);

-- The sessions between them, for the chips ("about session #8f2a · RTX 4080 Laptop"): only the GPU, never the laptop's
-- own name or its owner's.
CREATE TABLE messaging.thread_sessions (
    session_id  uuid        PRIMARY KEY,
    thread_id   uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    gpu         text,
    started_at  timestamptz NOT NULL
);
CREATE INDEX thread_sessions_by_thread ON messaging.thread_sessions (thread_id, started_at DESC);

-- id is a UUIDv7, so it orders the thread. sender is a side, and sender_id the account, for the limits. kind 'renamed'
-- is the line "now @newname", once, when the sender changed their username; its body is the new name. kind 'erased' is
-- a message whose account was deleted: its words are gone, and the other side sees that something was there. A hidden
-- message is kept, for the report and its appeal, and shown to nobody but the admins.
CREATE TABLE messaging.messages (
    id            uuid        PRIMARY KEY,
    thread_id     uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    sender        text        NOT NULL CHECK (sender IN ('renter', 'host')),
    sender_id     uuid,
    kind          text        NOT NULL DEFAULT 'text' CHECK (kind IN ('text', 'renamed', 'erased')),
    body          text        NOT NULL CHECK (length(body) <= 2000),
    session_id    uuid,
    created_at    timestamptz NOT NULL,
    hidden_at     timestamptz,
    hidden_by     uuid,
    hidden_reason text,
    version       bigint      NOT NULL DEFAULT 0,
    CONSTRAINT messages_hidden_says_why CHECK ((hidden_at IS NULL) = (hidden_reason IS NULL)),
    CONSTRAINT messages_have_words_until_erased CHECK ((kind = 'erased') = (body = ''))
);
CREATE INDEX messages_by_thread ON messaging.messages (thread_id, id DESC);
-- The limits count a sender's newest messages; erasure finds them.
CREATE INDEX messages_by_sender ON messaging.messages (sender_id, created_at DESC) WHERE sender_id IS NOT NULL;

-- Where each side has read to: everything after last_read is unread.
CREATE TABLE messaging.read_positions (
    thread_id  uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    side       text        NOT NULL CHECK (side IN ('renter', 'host')),
    last_read  uuid        NOT NULL,
    read_at    timestamptz NOT NULL,
    PRIMARY KEY (thread_id, side)
);

-- A side that blocked the other: neither can send while it stands, and both can still read what's there.
CREATE TABLE messaging.blocks (
    thread_id   uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    side        text        NOT NULL CHECK (side IN ('renter', 'host')),
    blocked_at  timestamptz NOT NULL,
    PRIMARY KEY (thread_id, side)
);

-- When each side was last emailed about the thread: at most once an hour.
CREATE TABLE messaging.digests (
    thread_id  uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    side       text        NOT NULL CHECK (side IN ('renter', 'host')),
    sent_at    timestamptz NOT NULL,
    PRIMARY KEY (thread_id, side)
);

-- A report of a thread, or of one message in it. Only a report lets an admin read the thread, and each read is in the
-- access log with its reason.
CREATE TABLE messaging.reports (
    id            uuid        PRIMARY KEY,
    thread_id     uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    message_id    uuid        REFERENCES messaging.messages (id) ON DELETE SET NULL,
    reporter      text        NOT NULL CHECK (reporter IN ('renter', 'host')),
    reporter_id   uuid,
    reason        text        NOT NULL CHECK (reason IN ('spam', 'abuse', 'pay_outside', 'unsafe_or_illegal', 'other')),
    details       text        CHECK (length(details) <= 1000),
    created_at    timestamptz NOT NULL,
    state         text        NOT NULL DEFAULT 'open' CHECK (state IN ('open', 'resolved')),
    resolved_at   timestamptz,
    resolved_by   uuid,
    outcome       text        CHECK (outcome IN ('no_action', 'hidden', 'warned', 'restricted', 'suspended')),
    version       bigint      NOT NULL DEFAULT 0,
    CONSTRAINT reports_resolved_says_how CHECK ((state = 'resolved') = (outcome IS NOT NULL))
);
CREATE INDEX reports_open ON messaging.reports (created_at) WHERE state = 'open';
CREATE INDEX reports_by_thread ON messaging.reports (thread_id, created_at DESC);

-- Someone Trust & Safety has stopped from sending, until a time; reading goes on.
CREATE TABLE messaging.restrictions (
    user_id        uuid        PRIMARY KEY,
    until          timestamptz NOT NULL,
    reason         text        NOT NULL,
    restricted_by  uuid        NOT NULL,
    restricted_at  timestamptz NOT NULL,
    version        bigint      NOT NULL DEFAULT 0
);

CREATE TABLE messaging.idempotency_keys (
    user_id           uuid        NOT NULL,
    idempotency_key   text        NOT NULL,
    request_hash      bytea       NOT NULL,
    state             text        NOT NULL CHECK (state IN ('in_progress', 'completed')),
    response_status   integer,
    response_location text,
    response_body     text,
    locked_at         timestamptz NOT NULL,
    created_at        timestamptz NOT NULL,
    expires_at        timestamptz NOT NULL,
    PRIMARY KEY (user_id, idempotency_key)
);

CREATE TRIGGER messages_version BEFORE UPDATE ON messaging.messages
    FOR EACH ROW EXECUTE FUNCTION identity.bump_version();
CREATE TRIGGER reports_version BEFORE UPDATE ON messaging.reports
    FOR EACH ROW EXECUTE FUNCTION identity.bump_version();
CREATE TRIGGER restrictions_version BEFORE UPDATE ON messaging.restrictions
    FOR EACH ROW EXECUTE FUNCTION identity.bump_version();

GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA messaging TO idleo_application;

-- The kill switch, paused until the product owner runs it (ADR 0056).
INSERT INTO flags.flags (key, paused, reason, changed_at)
VALUES ('messages', true, 'Messages start paused, until the product owner turns them on.', now());

-- A report is due in a day.
INSERT INTO queues.sla_targets (sla, resolve_minutes, pauses, updated_at) VALUES ('message-report', 1440, false, now());

-- The warning the ladder gives for what someone wrote, as a renter and as a host.
INSERT INTO trust.enforcement_templates (id, role, step, title, body, clause) VALUES
    ('renter-messages-warn', 'renter', 'warn', 'A warning about your messages',
     'What you wrote to a host broke our rules. Nothing has changed on your account this time, but it counts against it for a while.',
     'The Terms, on messages'),
    ('host-messages-warn', 'host', 'warn', 'A warning about your messages',
     'What you wrote to a renter broke our rules. Nothing has changed on your account this time, but it counts against it for a while.',
     'The host terms, on messages');

-- Trust & Safety reads a reported thread and acts on it; the Owner can too.
INSERT INTO identity.admin_role_permissions (role_id, permission) VALUES
    ('owner', 'messages.read'), ('trust_safety', 'messages.read'),
    ('owner', 'messages.moderate'), ('trust_safety', 'messages.moderate');
