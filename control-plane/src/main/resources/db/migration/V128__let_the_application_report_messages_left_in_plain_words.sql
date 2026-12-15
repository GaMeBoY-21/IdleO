-- The backfill (MessageSealing) runs as the application and writes its report to messaging.sealing_progress (V127),
-- which V127 didn't grant it (V61: a migration that creates a table grants the role what the table needs).

GRANT SELECT, INSERT, UPDATE, DELETE ON messaging.sealing_progress TO idleo_application;
