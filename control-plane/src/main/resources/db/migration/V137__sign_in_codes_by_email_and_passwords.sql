-- Signing in with a code sent by email, and passwords (ADR 0084).

-- Each code asked for: the limits per email, device and address, the day's ceiling, the code's keyed hash and the sign-in
-- link's own code, sealed. Both go the moment the code is used, replaced, wrong for the last time or ten minutes old. Then
-- only keyed hashes are left (HMAC under the invite-code key), never the address or where it was asked from. confirmed_at
-- is our own record that whoever typed the code opened this email: the provider calls a password and a link by one name.
CREATE TABLE identity.email_codes (
    id           uuid        PRIMARY KEY,
    asked_at     timestamptz NOT NULL,
    expires_at   timestamptz NOT NULL,
    email_hash   bytea       NOT NULL,
    device_hash  bytea       NOT NULL,
    address_hash bytea       NOT NULL,
    code_hash    bytea,
    link_sealed  bytea,
    tries        smallint    NOT NULL DEFAULT 0 CHECK (tries BETWEEN 0 AND 5),
    confirmed_at timestamptz,
    CHECK ((code_hash IS NULL) = (link_sealed IS NULL)),
    CHECK (confirmed_at IS NULL OR code_hash IS NULL)
);
CREATE INDEX email_codes_asked_at ON identity.email_codes (asked_at);
CREATE INDEX email_codes_email ON identity.email_codes (email_hash, asked_at);
CREATE INDEX email_codes_device ON identity.email_codes (device_hash, asked_at);
CREATE INDEX email_codes_address ON identity.email_codes (address_hash, asked_at);
CREATE INDEX email_codes_live ON identity.email_codes (expires_at) WHERE code_hash IS NOT NULL;

-- When the person last chose a password, null for none. The password itself is only ever the sign-in provider's.
ALTER TABLE identity.users ADD COLUMN password_set_at timestamptz;

GRANT SELECT, INSERT, UPDATE, DELETE ON identity.email_codes TO idleo_application;
