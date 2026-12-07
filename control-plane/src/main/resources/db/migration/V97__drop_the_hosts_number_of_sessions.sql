-- contract: a listing's number of sessions at once, which could only be 1, safe since 84ca1aa3
ALTER TABLE hosts.hosts DROP COLUMN max_concurrent_sessions;
