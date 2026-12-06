-- Each finished week (its Monday in India) whose owners are told what they earned: how far through them it is, by owner
-- id, so a restart carries on and no owner is told twice.
CREATE TABLE billing.earnings_weeks (
    week_start date        PRIMARY KEY,
    last_owner uuid,
    told       integer     NOT NULL DEFAULT 0 CHECK (told >= 0),
    done_at    timestamptz
);
GRANT SELECT, INSERT, UPDATE ON billing.earnings_weeks TO idleo_application;
