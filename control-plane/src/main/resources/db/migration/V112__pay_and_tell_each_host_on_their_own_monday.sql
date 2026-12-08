-- The weekly payouts on each host's own Monday (ADR 0066): a batch for each moment it's payday somewhere hosts are, so a batch is
-- named by that moment, and its payday is the date there.
ALTER TABLE payouts.runs ADD COLUMN pays_at timestamptz;
UPDATE payouts.runs SET pays_at = (payday + time '10:00') AT TIME ZONE 'Asia/Kolkata' WHERE kind = 'weekly';

-- The release before makes one batch a Monday, India's, and doesn't say when: this is when.
CREATE FUNCTION payouts.weekly_run_pays_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.kind = 'weekly' AND NEW.pays_at IS NULL THEN
        NEW.pays_at := (NEW.payday + time '10:00') AT TIME ZONE 'Asia/Kolkata';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER runs_pays_at BEFORE INSERT ON payouts.runs FOR EACH ROW EXECUTE FUNCTION payouts.weekly_run_pays_at();
CREATE UNIQUE INDEX runs_one_a_payday ON payouts.runs (pays_at) WHERE kind = 'weekly';
-- contract: one batch a date is now one a moment, which the index above keeps for the release before too, safe since 9210efba
DROP INDEX payouts.runs_one_weekly;
CREATE INDEX batch_items_by_user ON payouts.batch_items (user_id);

-- Each finished week whose owners are told what they earned, for the owners of one time zone: their own Monday to Sunday. It
-- takes over from earnings_weeks, India's week for everyone, which the release before still reads.
CREATE TABLE billing.earnings_zone_weeks (
    zone       text        NOT NULL CHECK (zone <> ''),
    week_start date        NOT NULL,
    last_owner uuid,
    told       integer     NOT NULL DEFAULT 0 CHECK (told >= 0),
    done_at    timestamptz,
    PRIMARY KEY (zone, week_start)
);
GRANT SELECT, INSERT, UPDATE ON billing.earnings_zone_weeks TO idleo_application;
INSERT INTO billing.earnings_zone_weeks (zone, week_start, last_owner, told, done_at)
SELECT 'Asia/Kolkata', week_start, last_owner, told, done_at FROM billing.earnings_weeks;
