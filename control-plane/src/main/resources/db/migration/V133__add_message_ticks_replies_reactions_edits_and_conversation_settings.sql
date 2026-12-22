-- Ticks, replies, reactions, edits and deletes, and each person's own way of keeping their conversations (ADR 0082).
-- Only new tables and nullable columns, so the release before goes on working during the canary (ADR 0046).

-- reply_to is the quoted message's id alone, never a copy of its words. A message deleted for both keeps its line as
-- kind 'erased' with deleted_at set, so it has no words here: they move to message_versions, sealed, for a report.
ALTER TABLE messaging.messages ADD COLUMN reply_to uuid;
ALTER TABLE messaging.messages ADD COLUMN edited_at timestamptz;
ALTER TABLE messaging.messages ADD COLUMN deleted_at timestamptz;

-- The words a message had before an edit, or before it was deleted for both: sealed with the message's and the
-- version's ids as associated data, shown in a report's view and in the writer's own export, nowhere else.
CREATE TABLE messaging.message_versions (
    id           uuid        PRIMARY KEY,
    message_id   uuid        NOT NULL REFERENCES messaging.messages (id) ON DELETE CASCADE,
    thread_id    uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    sender_id    uuid        NOT NULL,
    why          text        NOT NULL CHECK (why IN ('edited', 'deleted')),
    body_sealed  bytea       NOT NULL,
    replaced_at  timestamptz NOT NULL
);
CREATE INDEX message_versions_by_message ON messaging.message_versions (message_id, id);
CREATE INDEX message_versions_by_thread ON messaging.message_versions (thread_id);
CREATE INDEX message_versions_by_sender ON messaging.message_versions (sender_id);

-- One reaction for each side on each message.
CREATE TABLE messaging.reactions (
    message_id  uuid        NOT NULL REFERENCES messaging.messages (id) ON DELETE CASCADE,
    side        text        NOT NULL CHECK (side IN ('renter', 'host')),
    thread_id   uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    user_id     uuid        NOT NULL,
    emoji       text        NOT NULL,
    reacted_at  timestamptz NOT NULL,
    PRIMARY KEY (message_id, side)
);
CREATE INDEX reactions_by_thread ON messaging.reactions (thread_id);
CREATE INDEX reactions_by_user ON messaging.reactions (user_id);

-- "Delete for me": a message one side no longer sees. The other side still does.
CREATE TABLE messaging.removals (
    message_id  uuid        NOT NULL REFERENCES messaging.messages (id) ON DELETE CASCADE,
    side        text        NOT NULL CHECK (side IN ('renter', 'host')),
    thread_id   uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    removed_at  timestamptz NOT NULL,
    PRIMARY KEY (message_id, side)
);
CREATE INDEX removals_by_thread ON messaging.removals (thread_id, side);

-- The newest message of the other side that an app of this side was given: two ticks. Only ever moves forward.
CREATE TABLE messaging.delivered_positions (
    thread_id       uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    side            text        NOT NULL CHECK (side IN ('renter', 'host')),
    last_delivered  uuid        NOT NULL,
    delivered_at    timestamptz NOT NULL,
    PRIMARY KEY (thread_id, side)
);

-- What this side has seen, as the other side may be told: each row covers the messages after after_id up to up_to_id,
-- seen at seen_at. Written only while this side has seen ticks on and neither side blocks. A null seen_at is "seen, at
-- a time nobody recorded".
CREATE TABLE messaging.seen_marks (
    thread_id  uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    side       text        NOT NULL CHECK (side IN ('renter', 'host')),
    up_to_id   uuid        NOT NULL,
    after_id   uuid        NOT NULL,
    seen_at    timestamptz,
    PRIMARY KEY (thread_id, side, up_to_id)
);
-- What was read before this release shows as seen, with no time: none was kept that could be trusted.
INSERT INTO messaging.seen_marks (thread_id, side, up_to_id, after_id, seen_at)
SELECT thread_id, side, last_read, '00000000-0000-0000-0000-000000000000', NULL FROM messaging.read_positions;

-- "Seen ticks" and "Show when I'm online", both on unless turned off; each works both ways.
CREATE TABLE messaging.preferences (
    user_id      uuid        PRIMARY KEY,
    seen_ticks   boolean     NOT NULL,
    show_online  boolean     NOT NULL,
    updated_at   timestamptz NOT NULL
);

-- One side's own keeping of a conversation, never shown to the other. muted_until is the year 9999 for always.
CREATE TABLE messaging.thread_settings (
    thread_id         uuid        NOT NULL REFERENCES messaging.threads (id) ON DELETE CASCADE,
    side              text        NOT NULL CHECK (side IN ('renter', 'host')),
    pinned_at         timestamptz,
    muted_until       timestamptz,
    archived_at       timestamptz,
    marked_unread_at  timestamptz,
    updated_at        timestamptz NOT NULL,
    PRIMARY KEY (thread_id, side)
);

GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA messaging TO idleo_application;
