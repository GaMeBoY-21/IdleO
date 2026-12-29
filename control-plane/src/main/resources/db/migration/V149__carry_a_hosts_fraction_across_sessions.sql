-- What's left of each laptop's share below a minor unit of its currency, in six-thousandths of one (ADR 0098): carried
-- from one settlement to the next, across sessions. It isn't money: it's paid once it makes a whole minor unit.
CREATE TABLE billing.host_remainders (
    host_id  uuid   NOT NULL,
    currency text   NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    units    bigint NOT NULL,
    PRIMARY KEY (host_id, currency)
);

-- Each change to it, once a ledger transaction: what a settlement added to what the laptop is due (entitled, in the
-- same units) and charged the renter for it, or what a waiver took back of both.
CREATE TABLE billing.host_remainder_changes (
    txn_id       uuid   NOT NULL,
    host_id      uuid   NOT NULL,
    currency     text   NOT NULL,
    entitled     bigint NOT NULL,
    amount_paise bigint NOT NULL,
    delta        bigint NOT NULL,
    PRIMARY KEY (txn_id, host_id, currency)
);

GRANT SELECT, INSERT, UPDATE ON billing.host_remainders TO idleo_application;
GRANT SELECT, INSERT ON billing.host_remainder_changes TO idleo_application;
