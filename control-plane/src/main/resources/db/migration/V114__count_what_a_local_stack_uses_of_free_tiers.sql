-- What a local stack on the real services has used of their free tiers (docs/runbooks/real-services.md): in the database, so
-- a restart never starts a day's count again. Only such a stack writes here; production has its own limits and no rows.
CREATE TABLE sessions.storage_operations (
    day     date   PRIMARY KEY,
    class_a bigint NOT NULL CHECK (class_a >= 0)
);

-- The bucket's last listing: the bytes in it beside the uploads sessions.uploads has.
CREATE TABLE sessions.storage_listings (
    only_one    boolean     PRIMARY KEY DEFAULT true CHECK (only_one),
    other_bytes bigint      NOT NULL CHECK (other_bytes >= 0),
    listed_at   timestamptz NOT NULL
);

CREATE TABLE notifications.email_days (
    day    date   PRIMARY KEY,
    emails bigint NOT NULL CHECK (emails >= 0)
);

GRANT SELECT, INSERT, UPDATE ON sessions.storage_operations, sessions.storage_listings, notifications.email_days
    TO idleo_application;
