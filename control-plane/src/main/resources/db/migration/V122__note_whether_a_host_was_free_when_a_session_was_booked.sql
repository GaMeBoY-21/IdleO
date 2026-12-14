-- Whether a matching host was free when the session was booked: true once the booking's own match offered it one (ADR
-- 0076). Only such sessions count towards the wait for a GPU's objective; null for one booked while starts were paused or
-- presence couldn't be read, and for every session booked before this column. A column with no default changes no row.
ALTER TABLE sessions.sessions ADD COLUMN host_free_at_booking boolean;
