-- How a new environment starts (ADR 0069). Production may come up with every country closed (scripts/go-online/launch.sh
-- --closed), so that it runs, and every step of going online is proven on the real server, before its lawyer's texts are
-- final; two admins then open India in the console, which refuses while its texts are drafts (docs/runbooks/markets.md).
-- The setting is the migration Job's IDLEO_MARKETS_START_CLOSED (the chart's markets.startClosed), read by Flyway as a
-- placeholder: false anywhere else, where this changes nothing. Like every migration it runs once, when the database is
-- made, so the setting means nothing afterwards.
UPDATE markets.markets
SET renting = false, hosting = false
WHERE '${markets-start-closed}' = 'true';
