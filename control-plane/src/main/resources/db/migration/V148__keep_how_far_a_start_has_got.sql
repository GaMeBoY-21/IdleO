-- While an attempt is PREPARING its laptop downloads its inputs and the checkpoint it carries on from (ADR 0097): the
-- bytes so far, from its heartbeats, and when they or its image's download last grew. A start fails when they stop
-- moving, not when they're slow. Both stay empty for an app that doesn't report them.
ALTER TABLE sessions.attempts ADD COLUMN staged_bytes bigint;
ALTER TABLE sessions.attempts ADD COLUMN progress_at timestamptz;
