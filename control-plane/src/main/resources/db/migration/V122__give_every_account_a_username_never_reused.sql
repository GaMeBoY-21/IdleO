-- Usernames (ADR 0077): every account has one, and no two accounts ever share one. People see each other only as
-- @username, never by name, email or number. The column starts nullable (expand, ADR 0046): an account made before it
-- chooses one at its next sign-in, and the API refuses its other calls until it does. A later release makes it NOT NULL,
-- once every account has one (the contract step, docs/runbooks/usernames.md).
--
-- Stored lowercase, 3 to 20 characters of a-z, 0-9 and single '.' or '_' between them, starting with a letter: ASCII only,
-- so a look-alike letter from another alphabet can't pass for someone. The unique index is on the normalised form, so
-- two people racing for one name can't both have it.
--
-- lock: identity.users is the pilot's few accounts and the column is new and empty, so the checks and the partial index
-- read a few thousand rows at most, in milliseconds.
ALTER TABLE identity.users ADD COLUMN username text
    CONSTRAINT users_username_form CHECK (username ~ '^[a-z][a-z0-9]*([._][a-z0-9]+)*$' AND length(username) BETWEEN 3 AND 20);
-- When the person last chose it: a change waits 30 days from here.
ALTER TABLE identity.users ADD COLUMN username_chosen_at timestamptz;
CREATE UNIQUE INDEX users_username ON identity.users (lower(username)) WHERE username IS NOT NULL;
-- An erased account keeps no name (ADR 0037).
ALTER TABLE identity.users
    ADD CONSTRAINT users_erased_holds_no_username CHECK (status <> 'erased' OR username IS NULL);

-- Every username ever claimed, kept for good: the name is the key, so a name an account held, renamed away from or took
-- with it when it was deleted is never anyone else's, and nobody can pass for a person who renamed or left. The row of
-- the name an account holds now has no released_at. Erasing an account clears user_id: the name stays retired, tied to
-- no one.
CREATE TABLE identity.usernames (
    name             text        PRIMARY KEY
        CHECK (name ~ '^[a-z][a-z0-9]*([._][a-z0-9]+)*$' AND length(name) BETWEEN 3 AND 20),
    user_id          uuid,
    claimed_at       timestamptz NOT NULL,
    released_at      timestamptz,
    released_because text        CHECK (released_because IN ('renamed', 'renamed_by_admin', 'account_deleted')),
    CONSTRAINT usernames_released_says_why CHECK ((released_at IS NULL) = (released_because IS NULL))
);
-- An account's names, newest first: the console's history, and the one it holds.
CREATE INDEX usernames_by_user ON identity.usernames (user_id, claimed_at DESC) WHERE user_id IS NOT NULL;
GRANT SELECT, INSERT, UPDATE ON identity.usernames TO idleo_application;

-- Trust & Safety may make someone choose a new name (an abusive or impersonating one); every admin who can read users
-- sees the names and their history.
INSERT INTO identity.admin_role_permissions (role_id, permission) VALUES
    ('owner', 'usernames.reset'), ('trust_safety', 'usernames.reset');
