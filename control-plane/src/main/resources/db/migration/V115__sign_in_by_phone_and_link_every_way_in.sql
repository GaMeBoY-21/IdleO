-- Phone sign-in and the ways into one account (ADR 0068).

-- The number the sign-in provider proved, in E.164, followed from the ID token like the email: one account a number.
-- ways_in is what the provider says the account can sign in with (google, email, phone); ways_in_seen_at the issue time
-- of the token it was read from, so an older token never undoes what a newer one said.
ALTER TABLE identity.users ADD COLUMN phone_number text CHECK (phone_number ~ '^\+[1-9][0-9]{6,14}$');
ALTER TABLE identity.users ADD COLUMN ways_in text[] NOT NULL DEFAULT '{}';
ALTER TABLE identity.users ADD COLUMN ways_in_seen_at timestamptz;
CREATE UNIQUE INDEX users_phone_number ON identity.users (phone_number) WHERE phone_number IS NOT NULL;
-- The console finds a person by the last digits of their number, however it was typed.
CREATE INDEX users_phone_number_reversed ON identity.users (reverse(phone_number) text_pattern_ops)
    WHERE phone_number IS NOT NULL;

-- A recycled number (ADR 0068): a phone sign-in to an account unused for 90 days. 'email' until the person signs in once
-- with the account's email; 'support' (no email to ask) until support clears it.
ALTER TABLE identity.users ADD COLUMN number_check text CHECK (number_check IN ('email', 'support'));
ALTER TABLE identity.users ADD COLUMN number_check_since timestamptz;
ALTER TABLE identity.users ADD CONSTRAINT users_number_check_since
    CHECK ((number_check IS NULL) = (number_check_since IS NULL));

-- Removing or changing a way in: allowed for five minutes after a fresh sign-in or a passkey asked for it.
CREATE TABLE identity.way_in_permits (
    user_id uuid        NOT NULL REFERENCES identity.users (id),
    way     text        NOT NULL CHECK (way IN ('google', 'email', 'phone')),
    until   timestamptz NOT NULL,
    PRIMARY KEY (user_id, way)
);

-- Each SMS code asked for through the app, before the provider sends it: the limits per number, device and address, and
-- the day's cap. Only keyed hashes (HMAC under the invite-code key), never the number or the address.
CREATE TABLE identity.phone_code_requests (
    id           uuid        PRIMARY KEY,
    asked_at     timestamptz NOT NULL,
    number_hash  bytea       NOT NULL,
    device_hash  bytea       NOT NULL,
    address_hash bytea       NOT NULL,
    country      text        NOT NULL CHECK (country ~ '^[A-Z]{2}$')
);
CREATE INDEX phone_code_requests_asked_at ON identity.phone_code_requests (asked_at);
CREATE INDEX phone_code_requests_number ON identity.phone_code_requests (number_hash, asked_at);
CREATE INDEX phone_code_requests_device ON identity.phone_code_requests (device_hash, asked_at);
CREATE INDEX phone_code_requests_address ON identity.phone_code_requests (address_hash, asked_at);

-- A person's passkeys (ADR 0068): never a way to sign in, only a faster fresh sign-in. The same shape as an admin's.
CREATE TABLE identity.user_passkeys (
    id                 uuid        PRIMARY KEY,
    user_id            uuid        NOT NULL REFERENCES identity.users (id),
    name               text        NOT NULL CHECK (name <> ''),
    credential_id      bytea       NOT NULL UNIQUE,
    public_key         bytea       NOT NULL,
    signature_count    bigint      NOT NULL,
    uv_initialized     boolean     NOT NULL,
    backup_eligible    boolean     NOT NULL,
    backup_state       boolean     NOT NULL,
    transports         text[]      NOT NULL,
    attestation_object bytea       NOT NULL,
    client_data_json   bytea       NOT NULL,
    created_at         timestamptz NOT NULL,
    last_used_at       timestamptz
);
CREATE INDEX user_passkeys_user ON identity.user_passkeys (user_id);
CREATE TABLE identity.user_passkey_challenges (
    id         uuid        PRIMARY KEY,
    user_id    uuid        NOT NULL REFERENCES identity.users (id),
    kind       text        NOT NULL CHECK (kind IN ('register', 'assert')),
    challenge  bytea       NOT NULL,
    expires_at timestamptz NOT NULL,
    used_at    timestamptz
);
CREATE INDEX user_passkey_challenges_expires ON identity.user_passkey_challenges (expires_at);

-- A passkey tap that made this sign-in (its auth_time) fresh again, as if the person had just signed in.
CREATE TABLE identity.passkey_proofs (
    user_id      uuid        NOT NULL REFERENCES identity.users (id),
    signed_in_at timestamptz NOT NULL,
    proved_at    timestamptz NOT NULL,
    PRIMARY KEY (user_id, signed_in_at)
);
CREATE INDEX passkey_proofs_proved_at ON identity.passkey_proofs (proved_at);

GRANT SELECT, INSERT, UPDATE, DELETE ON identity.way_in_permits, identity.phone_code_requests, identity.user_passkeys,
    identity.user_passkey_challenges, identity.passkey_proofs TO idleo_application;
