-- Every support email goes through an outbox (ADR 0105): the ticket or answer and the email it owes are written in one
-- transaction, sending happens after, and each email's state is kept and shown beside its message. An email's
-- Message-ID is its row's id on the sender's domain, so it has the same one however often it's tried. No address and no
-- words are kept here: both are read from the ticket when it's sent, so erasing a ticket leaves nothing to send.
CREATE TABLE support.emails (
    id              uuid        PRIMARY KEY,
    ticket_id       uuid        NOT NULL REFERENCES support.tickets (id) ON DELETE CASCADE,
    -- The message it carries (an admin's answer); none for what we send of our own.
    message_id      uuid        REFERENCES support.messages (id) ON DELETE CASCADE,
    kind            text        NOT NULL CHECK (kind IN ('received', 'answer', 'reminder', 'fixed', 'closed')),
    state           text        NOT NULL CHECK (state IN ('queued', 'sent', 'failed')),
    attempts        integer     NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL,
    claimed_until   timestamptz,
    created_at      timestamptz NOT NULL,
    sent_at         timestamptz,
    failed_at       timestamptz,
    -- Why it hasn't arrived: refused by the mail server, bounced, or waiting for tomorrow's share of the day's emails.
    failure         text        CHECK (failure IN ('refused', 'bounced', 'daily-limit', 'no-address')),
    -- An admin asked to send it again, to an address that had bounced.
    forced          boolean     NOT NULL DEFAULT false,
    CHECK ((state = 'sent') = (sent_at IS NOT NULL) OR state = 'failed'),
    CHECK ((state = 'failed') = (failed_at IS NOT NULL))
);

CREATE INDEX emails_due ON support.emails (next_attempt_at) WHERE state = 'queued';
CREATE INDEX emails_by_ticket ON support.emails (ticket_id, created_at);
CREATE INDEX emails_by_message ON support.emails (message_id) WHERE message_id IS NOT NULL;
GRANT SELECT, INSERT, UPDATE, DELETE ON support.emails TO idleo_application;

-- A message sent twice (a double click, a retry after a lost answer) makes one ticket (IdempotentRequests).
CREATE TABLE support.idempotency_keys (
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
CREATE INDEX support_idempotency_keys_expired ON support.idempotency_keys (expires_at);
GRANT SELECT, INSERT, UPDATE, DELETE ON support.idempotency_keys TO idleo_application;

ALTER TABLE notifications.notifications ADD COLUMN email_held_until timestamptz;
