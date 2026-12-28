-- An API key's own scopes, end date and monthly spending limit, and where it was last used from (ADR 0088).

-- 'read' and 'full' stay as named sets; a 'custom' key has its scopes in a list. The release before reads any other word
-- as an error, so while it still serves it refuses a custom key rather than giving it more than it was made for.
-- contract: the check that allowed only read and full makes way for a wider one, and the release before writes only those two, safe since 0d71a1ae
ALTER TABLE identity.api_keys DROP CONSTRAINT api_keys_scope_check;
ALTER TABLE identity.api_keys
    ADD CONSTRAINT api_keys_scope_check CHECK (scope IN ('read', 'full', 'custom')) NOT VALID;

ALTER TABLE identity.api_keys
    ADD COLUMN scopes text[],
    ADD COLUMN expires_at timestamptz,
    ADD COLUMN month_limit bigint,
    ADD COLUMN month_limit_currency text,
    -- The country the address of its last use looked like, as the edge says; the address itself is never kept here.
    ADD COLUMN last_used_country text,
    ADD COLUMN unused_told_at timestamptz;
ALTER TABLE identity.api_keys
    ADD CONSTRAINT api_keys_custom_names_its_scopes CHECK ((scope = 'custom') = (scopes IS NOT NULL)) NOT VALID,
    ADD CONSTRAINT api_keys_month_limit CHECK (month_limit > 0 AND month_limit_currency IS NOT NULL
        OR month_limit IS NULL AND month_limit_currency IS NULL) NOT VALID;

-- What a command line asked to be able to do; null for one from before it said, which gets a full key as it always did.
ALTER TABLE identity.cli_logins ADD COLUMN scopes text[];

-- The API key a session was booked with, null for one booked in the browser: what a key's monthly limit counts.
ALTER TABLE sessions.sessions ADD COLUMN api_key_id uuid;
