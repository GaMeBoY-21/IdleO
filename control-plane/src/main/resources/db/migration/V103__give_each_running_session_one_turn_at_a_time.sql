-- When metering last went over a session (ADR 0065): the instances share the running ones, each gone over every 15 seconds by
-- one of them, where each instance went over all of them every 5.
ALTER TABLE metering.metered_sessions ADD COLUMN turn_at timestamptz;
