-- The checkpoint contract (ADR 0095). Every column is new and may be null, so the release before writes as it did.

-- Whether the job may start again from the beginning on another laptop when it has saved nothing. Null is a session
-- booked before the question was asked: it may, as it could then.
ALTER TABLE sessions.sessions ADD COLUMN restartable boolean;

-- The image the attempt ran, by digest, so that a job that moves runs the same one.
ALTER TABLE sessions.attempts ADD COLUMN image text;

-- What each checkpoint was saved from and what it holds. size_bytes is what storage lists; job_step, memory_used_mb,
-- cuda_version, frameworks and contract are what the job itself wrote beside it, and are shown as the job's word.
ALTER TABLE sessions.checkpoints ADD COLUMN size_bytes bigint;
ALTER TABLE sessions.checkpoints ADD COLUMN gpu_model text;
ALTER TABLE sessions.checkpoints ADD COLUMN gpu_vram_mb integer;
ALTER TABLE sessions.checkpoints ADD COLUMN driver_version text;
ALTER TABLE sessions.checkpoints ADD COLUMN image text;
ALTER TABLE sessions.checkpoints ADD COLUMN contract integer;
ALTER TABLE sessions.checkpoints ADD COLUMN job_step bigint;
ALTER TABLE sessions.checkpoints ADD COLUMN memory_used_mb integer;
ALTER TABLE sessions.checkpoints ADD COLUMN cuda_version text;
ALTER TABLE sessions.checkpoints ADD COLUMN frameworks text;

-- A checkpoint that can't be carried on from: damaged in storage, or a job that failed at its start on it.
ALTER TABLE sessions.checkpoints ADD COLUMN set_aside_at timestamptz;
ALTER TABLE sessions.checkpoints ADD COLUMN set_aside_reason text;
