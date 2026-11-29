-- Signing out everywhere (ADR 0062, F-07): an ID token from a sign-in before this time is refused, whoever holds it,
-- however recently it was refreshed. Null: nothing has been signed out.
ALTER TABLE identity.users ADD COLUMN tokens_valid_after timestamptz;
