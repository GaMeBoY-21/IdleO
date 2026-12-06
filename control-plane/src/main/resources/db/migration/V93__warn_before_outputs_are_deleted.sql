-- When a session's renter was told its outputs are about to be deleted (retention.periods.outputs).
ALTER TABLE sessions.sessions ADD COLUMN outputs_notice_at timestamptz;
CREATE INDEX sessions_outputs_to_warn_about ON sessions.sessions (state_changed_at)
    WHERE state = 'COMPLETED' AND files_deleted_at IS NULL AND outputs_notice_at IS NULL;
