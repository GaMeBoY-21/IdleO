SET lock_timeout = '10min';
CREATE INDEX CONCURRENTLY ended_sessions_by_renter ON trust.ended_sessions (renter_id, ended_at);
SET lock_timeout = '1s';
