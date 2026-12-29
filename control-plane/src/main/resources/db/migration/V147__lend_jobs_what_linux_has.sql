-- What a job gets of a laptop's memory depends on what its Linux side has, which the app says, and on the disk limit its
-- owner set, which its owner's page needs to say what would let a job run. Both null from an app too old to say.
ALTER TABLE hosts.machines ADD COLUMN linux_memory_mb integer;
ALTER TABLE hosts.machines ADD COLUMN disk_limit_gb integer;

-- The memory a session's job gets, set as it's offered to a laptop, and kept for each attempt: a job that moves is only
-- offered a laptop that gives it what its first one did.
ALTER TABLE sessions.sessions ADD COLUMN memory_mb integer;
ALTER TABLE sessions.attempts ADD COLUMN memory_mb integer;
