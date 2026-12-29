SET lock_timeout = '10min';
CREATE INDEX CONCURRENTLY ended_sessions_by_host ON trust.ended_sessions (host_id, ended_at) WHERE host_id IS NOT NULL;
SET lock_timeout = '1s';
