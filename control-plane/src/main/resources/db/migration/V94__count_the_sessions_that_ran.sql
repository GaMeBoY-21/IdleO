-- The public count of sessions that ever ran (GET /v1/public/availability) reads this index, not the whole table.
CREATE INDEX sessions_that_ran ON sessions.sessions (started_at) WHERE started_at IS NOT NULL;
