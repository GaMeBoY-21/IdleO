-- Four more topics (bug reports, ideas, business, security), what a person may add to a message (a subject, a name, an
-- organisation, screenshots and a log), and bug reports as tickets with details beside them (ADR 0106).

-- Widened, never narrowed: every row there satisfies it, so it isn't re-checked under the lock, and the release before
-- writes only topics the new one allows.
-- contract: the topic check is replaced by a wider one, safe since da5ac68e
ALTER TABLE support.tickets DROP CONSTRAINT tickets_topic_check;
ALTER TABLE support.tickets ADD CONSTRAINT tickets_topic_check CHECK (topic IN (
    'session', 'money', 'hosting', 'account', 'privacy', 'report', 'grievance', 'bug', 'idea', 'business', 'security'))
    NOT VALID;

ALTER TABLE support.tickets ADD COLUMN subject text;
ALTER TABLE support.tickets ADD COLUMN name text;
ALTER TABLE support.tickets ADD COLUMN organisation text;

-- A screenshot or a log sent with a message. The file is support's own copy in object storage, made after checking and,
-- for a picture, re-encoding it; object_key is where.
CREATE TABLE support.attachments (
    id           uuid        PRIMARY KEY,
    ticket_id    uuid        NOT NULL REFERENCES support.tickets (id) ON DELETE CASCADE,
    message_id   uuid        NOT NULL REFERENCES support.messages (id) ON DELETE CASCADE,
    kind         text        NOT NULL CHECK (kind IN ('image', 'log')),
    name         text        NOT NULL,
    content_type text        NOT NULL CHECK (content_type IN ('image/png', 'image/jpeg', 'text/plain')),
    size_bytes   bigint      NOT NULL,
    object_key   text        NOT NULL,
    created_at   timestamptz NOT NULL
);
CREATE INDEX attachments_by_ticket ON support.attachments (ticket_id, created_at);
CREATE INDEX attachments_by_message ON support.attachments (message_id);
GRANT SELECT, INSERT, UPDATE, DELETE ON support.attachments TO idleo_application;

-- An upload made to send to support: one file, read by support once and then deleted.
CREATE TABLE sessions.support_uploads (
    upload_id  uuid        PRIMARY KEY REFERENCES sessions.uploads (id) ON DELETE CASCADE,
    user_id    uuid        NOT NULL,
    created_at timestamptz NOT NULL
);
CREATE INDEX support_uploads_by_user ON sessions.support_uploads (user_id, created_at);
GRANT SELECT, INSERT, DELETE ON sessions.support_uploads TO idleo_application;

-- A file to delete from storage. One whose row is gone, however it went (retention, erasure, a cascade), has no since
-- and goes at once. One being written has since: a ticket claims it when it commits, and one never claimed goes after
-- an hour, so a crash between writing a file and saving its message leaves nothing behind.
CREATE TABLE support.dead_objects (
    object_key text        PRIMARY KEY,
    since      timestamptz
);
GRANT SELECT, INSERT, UPDATE, DELETE ON support.dead_objects TO idleo_application;

CREATE FUNCTION support.bury_object() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO support.dead_objects (object_key) VALUES (OLD.object_key) ON CONFLICT DO NOTHING;
    RETURN OLD;
END
$$;
CREATE TRIGGER attachments_buried AFTER DELETE ON support.attachments
    FOR EACH ROW EXECUTE FUNCTION support.bury_object();

-- What a bug report has besides its ticket: one number for both. title, expected and steps are the person's words; page
-- to trace_id are what their browser added, shown to them before sending and left out if they chose.
CREATE TABLE support.bugs (
    ticket_id    uuid        PRIMARY KEY REFERENCES support.tickets (id) ON DELETE CASCADE,
    title        text        NOT NULL,
    stops        text        CHECK (stops IN ('blocked', 'workaround', 'small')),
    expected     text,
    steps        text,
    page         text,
    site         text,
    app_version  text,
    browser      text,
    system       text,
    window_size  text,
    language     text,
    error_type   text,
    trace_id     text,
    severity     text        NOT NULL CHECK (severity IN ('critical', 'major', 'minor', 'trivial')),
    state        text        NOT NULL CHECK (state IN (
                                 'new', 'confirmed', 'in_progress', 'fixed', 'duplicate', 'cannot_reproduce', 'not_a_bug',
                                 'wont_fix')),
    reason       text,
    fixed_in     text,
    area         text,
    assignee     uuid,
    -- The main report this is a duplicate of, by its ticket; not a key: the main one may be deleted first.
    duplicate_of uuid,
    link         text,
    created_at   timestamptz NOT NULL,
    updated_at   timestamptz NOT NULL,
    version      bigint      NOT NULL DEFAULT 1,
    CHECK ((state = 'duplicate') = (duplicate_of IS NOT NULL))
);
CREATE INDEX bugs_by_state ON support.bugs (state, created_at);
CREATE INDEX bugs_by_duplicate ON support.bugs (duplicate_of) WHERE duplicate_of IS NOT NULL;
CREATE INDEX bugs_title_trigram ON support.bugs USING gin (title public.gin_trgm_ops);
CREATE TRIGGER bugs_version BEFORE UPDATE ON support.bugs
    FOR EACH ROW WHEN (OLD.* IS DISTINCT FROM NEW.*)
    EXECUTE FUNCTION identity.bump_version();
GRANT SELECT, INSERT, UPDATE, DELETE ON support.bugs TO idleo_application;

-- Security reports are the Owner's and Trust & Safety's alone. Bugs: whoever answers people can work them.
INSERT INTO identity.admin_role_permissions (role_id, permission) VALUES
    ('owner', 'tickets.security'), ('trust_safety', 'tickets.security'),
    ('owner', 'bugs.read'), ('operations', 'bugs.read'), ('support', 'bugs.read'), ('trust_safety', 'bugs.read'),
    ('auditor', 'bugs.read'),
    ('owner', 'bugs.manage'), ('operations', 'bugs.manage'), ('support', 'bugs.manage');

INSERT INTO queues.sla_targets (sla, first_minutes, resolve_minutes, pauses, legal, updated_at)
VALUES ('security', 240, NULL, false, false, now());

-- Notes on a ticket (a bug is a ticket). One from someone who wasn't signed in is about no account.
ALTER TABLE console.notes ALTER COLUMN subject_user_id DROP NOT NULL;
-- contract: the note subject check is replaced by one that also takes tickets, safe since da5ac68e
ALTER TABLE console.notes DROP CONSTRAINT notes_subject_kind_check;
ALTER TABLE console.notes ADD CONSTRAINT notes_subject_kind_check
    CHECK (subject_kind IN ('user', 'host', 'session', 'payment', 'ticket')) NOT VALID;
