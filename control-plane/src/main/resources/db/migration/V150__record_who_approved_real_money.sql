-- What has been approved for real money (ADR 0099): with live keys, no payment is started and no payout is sent until
-- each approval its way needs is recorded here, with its document, its date and who gave it. Append-only: a withdrawal
-- is a row of its own, and each approval is what its latest row says.
CREATE TABLE billing.live_money_approvals (
    id            uuid        PRIMARY KEY,
    approval      text        NOT NULL CHECK (approval IN ('razorpay-payments', 'razorpayx-payouts', 'ca', 'lawyer')),
    action        text        NOT NULL CHECK (action IN ('recorded', 'withdrawn')),
    document      text,
    document_date date,
    given_by      text,
    reason        text        NOT NULL,
    recorded_by   uuid        NOT NULL,
    recorded_at   timestamptz NOT NULL,
    CHECK (action = 'withdrawn' OR (document IS NOT NULL AND document_date IS NOT NULL AND given_by IS NOT NULL))
);

CREATE INDEX live_money_approvals_latest ON billing.live_money_approvals (approval, recorded_at DESC, id DESC);

GRANT SELECT, INSERT ON billing.live_money_approvals TO idleo_application;
