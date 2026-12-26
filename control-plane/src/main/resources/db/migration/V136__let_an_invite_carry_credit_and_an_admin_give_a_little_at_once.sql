-- Free credit an invite brings, given as its code is used, and an invite nobody has used yet cancelled (ADR 0083). The
-- release before neither reads nor writes these: every code it makes brings none.
ALTER TABLE identity.invite_codes
    -- The admin who made it, for their allowance and for telling them; null for an operator's, and for the codes before.
    ADD COLUMN made_by         uuid,
    ADD COLUMN credit_paise    bigint,
    ADD COLUMN credit_currency text,
    -- Set in the transaction that gave the credit: used and still null is credit that's owed.
    ADD COLUMN credit_given_at timestamptz,
    ADD COLUMN cancelled_at    timestamptz,
    ADD COLUMN version         bigint NOT NULL DEFAULT 1,
    ADD CONSTRAINT invite_codes_credit CHECK (
        (credit_paise IS NULL) = (credit_currency IS NULL)
        AND (credit_paise IS NULL OR (credit_paise > 0 AND unlocks <> 'hosting' AND made_by IS NOT NULL))) NOT VALID,
    ADD CONSTRAINT invite_codes_credit_given CHECK (
        credit_given_at IS NULL OR (credit_paise IS NOT NULL AND used_at IS NOT NULL)) NOT VALID,
    ADD CONSTRAINT invite_codes_cancelled_unused CHECK (cancelled_at IS NULL OR used_at IS NULL) NOT VALID;

CREATE TRIGGER invite_codes_version
    BEFORE UPDATE ON identity.invite_codes
    FOR EACH ROW EXECUTE FUNCTION identity.bump_version();

-- What each admin has given without another's approval, and what the invites they made may still give: the free credit
-- counted against billing.credits.at-once-day-paise. A grant counts for 24 hours; an invite from when it's made until
-- it's cancelled or lapses, or for 24 hours after its credit is given.
CREATE TABLE billing.credit_allowance_uses (
    -- The invite's id, or one of its own for a grant.
    id           uuid        PRIMARY KEY,
    admin_id     uuid        NOT NULL,
    kind         text        NOT NULL CHECK (kind IN ('grant', 'invite')),
    amount_paise bigint      NOT NULL CHECK (amount_paise > 0),
    currency     text        NOT NULL CHECK (currency = 'INR'),
    created_at   timestamptz NOT NULL,
    expires_at   timestamptz,
    given_at     timestamptz,
    released_at  timestamptz,
    CHECK (kind = 'invite' OR given_at IS NOT NULL),
    CHECK (kind = 'grant' OR expires_at IS NOT NULL),
    CHECK (released_at IS NULL OR given_at IS NULL)
);

CREATE INDEX credit_allowance_uses_admin_idx ON billing.credit_allowance_uses (admin_id, created_at)
    WHERE released_at IS NULL;

GRANT SELECT, INSERT, UPDATE ON billing.credit_allowance_uses TO idleo_application;
