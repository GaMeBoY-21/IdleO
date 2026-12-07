-- The nightly wallet check's results are kept a year (ReconciliationRetention, ADR 0037), but their tables refused every
-- delete, and the application had no right to one: nothing was ever removed. A result still never changes, and can't be
-- removed in its first 30 days whatever the period is set to; after that the retention rule may.
CREATE FUNCTION billing.refuse_removing_recent_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    finished timestamptz;
BEGIN
    IF TG_TABLE_NAME = 'reconciliation_runs' THEN
        finished := OLD.finished_at;
    ELSE
        SELECT r.finished_at INTO finished FROM billing.reconciliation_runs r WHERE r.id = OLD.run_id;
    END IF;
    IF finished > now() - interval '30 days' THEN
        RAISE EXCEPTION '%.% keeps its last 30 days: DELETE is not allowed', TG_TABLE_SCHEMA, TG_TABLE_NAME
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN OLD;
END;
$$;

CREATE OR REPLACE TRIGGER reconciliation_runs_append_only
    BEFORE UPDATE ON billing.reconciliation_runs
    FOR EACH ROW EXECUTE FUNCTION billing.refuse_change();
CREATE TRIGGER reconciliation_runs_keep_recent
    BEFORE DELETE ON billing.reconciliation_runs
    FOR EACH ROW EXECUTE FUNCTION billing.refuse_removing_recent_check();
CREATE OR REPLACE TRIGGER reconciliation_mismatches_append_only
    BEFORE UPDATE ON billing.reconciliation_mismatches
    FOR EACH ROW EXECUTE FUNCTION billing.refuse_change();
CREATE TRIGGER reconciliation_mismatches_keep_recent
    BEFORE DELETE ON billing.reconciliation_mismatches
    FOR EACH ROW EXECUTE FUNCTION billing.refuse_removing_recent_check();

GRANT DELETE ON billing.reconciliation_runs, billing.reconciliation_mismatches TO idleo_application;
