-- contract: number_check's allowed values widen to take 'refused'; the release before writes only 'email' and 'support', and reads 'refused' as no check at all, safe since v0
ALTER TABLE identity.users DROP CONSTRAINT users_number_check_check;

-- A recycled number (ADR 0068) support found isn't the account's own: 'refused' until support clears it. A phone sign-in to
-- the account is refused while it stands; its other ways in still sign in.
ALTER TABLE identity.users ADD CONSTRAINT users_number_check_check
    CHECK (number_check IN ('email', 'support', 'refused'));

-- The console's queue of accounts waiting for support's check: the newest first, among the few rows that have one.
CREATE INDEX users_number_check ON identity.users (number_check, number_check_since) WHERE number_check IS NOT NULL;

INSERT INTO queues.sla_targets (sla, resolve_minutes, pauses, updated_at) VALUES ('number-check', 2880, false, now());
