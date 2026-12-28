-- What says a job ran, kept apart from what it's charged (ADR 0093). Nothing here is read by metering or billing.

-- A laptop that isn't open to every renter: 'checking' is a new one an admin approved, which only renter_id's job may use until it
-- has given the right answer; 'stopped' failed such a job, and gets no new one until an admin decides. No row: open.
CREATE TABLE hosts.host_checks (
    host_id   uuid        PRIMARY KEY REFERENCES hosts.hosts (id),
    state     text        NOT NULL CHECK (state IN ('checking', 'stopped')),
    renter_id uuid,
    since     timestamptz NOT NULL,
    CONSTRAINT host_checks_names_who_may CHECK (state = 'stopped' OR renter_id IS NOT NULL)
);

-- A whole laptop's earnings, held from payout while an admin decides about it. ref_id is the review that placed the hold.
CREATE TABLE billing.host_payout_holds (
    ref_id      uuid        PRIMARY KEY,
    host_id     uuid        NOT NULL,
    held_at     timestamptz NOT NULL,
    released_at timestamptz
);
CREATE INDEX host_payout_holds_open ON billing.host_payout_holds (host_id) WHERE released_at IS NULL;

-- Our own small jobs with an answer we can check. 'planned' is written before the booking, whose Idempotency-Key is its id.
CREATE TABLE trust.test_jobs (
    id             uuid        PRIMARY KEY,
    host_id        uuid        NOT NULL,
    before_opening boolean     NOT NULL,
    seed           bigint      NOT NULL,
    size           integer     NOT NULL CHECK (size > 0),
    blocks         integer     NOT NULL CHECK (blocks > 0),
    threshold      bigint      NOT NULL CHECK (threshold > 0),
    limit_seconds  integer     NOT NULL CHECK (limit_seconds > 0),
    max_spend      bigint      NOT NULL CHECK (max_spend > 0),
    currency       text        NOT NULL,
    state          text        NOT NULL CHECK (state IN ('planned', 'booked', 'passed', 'failed', 'no_answer')),
    session_id     uuid        UNIQUE,
    created_at     timestamptz NOT NULL,
    ended_at       timestamptz,
    seconds        integer,
    detail         text
);
CREATE UNIQUE INDEX test_jobs_one_at_a_time ON trust.test_jobs (host_id) WHERE state IN ('planned', 'booked');
CREATE INDEX test_jobs_by_time ON trust.test_jobs (created_at);

-- When each laptop's next one is due, and why the last try to book it was refused.
CREATE TABLE trust.test_turns (
    host_id uuid        PRIMARY KEY,
    next_at timestamptz NOT NULL,
    refusal text
);

-- What is known of each attempt once its session is settled: what storage received and when, by storage's clock; and what the
-- laptop's app said of its GPU.
CREATE TABLE trust.session_evidence (
    session_id        uuid        NOT NULL,
    attempt           integer     NOT NULL,
    host_id           uuid        NOT NULL,
    logs_files        integer     NOT NULL,
    logs_bytes        bigint      NOT NULL,
    logs_first        timestamptz,
    logs_last         timestamptz,
    checkpoints_files integer     NOT NULL,
    checkpoints_bytes bigint      NOT NULL,
    checkpoints_first timestamptz,
    checkpoints_last  timestamptz,
    outputs_files     integer     NOT NULL,
    outputs_bytes     bigint      NOT NULL,
    outputs_first     timestamptz,
    outputs_last      timestamptz,
    reported_minutes  integer     NOT NULL,
    charged_minutes   integer     NOT NULL,
    idle_minutes      integer     NOT NULL,
    avg_util_pct      integer,
    looked_at         timestamptz NOT NULL,
    PRIMARY KEY (session_id, attempt)
);
CREATE INDEX session_evidence_by_time ON trust.session_evidence (looked_at);

-- Settled sessions whose evidence hasn't been looked at yet.
CREATE TABLE trust.evidence_due (
    session_id uuid        PRIMARY KEY,
    since      timestamptz NOT NULL
);

-- Whether a review is about the renter, as every one was, or only about the laptop: then the renter is neither suspended,
-- banned nor refunded, and may delete their account.
ALTER TABLE trust.abuse_items ADD COLUMN about text NOT NULL DEFAULT 'renter';

-- Four more kinds of signal, about a laptop.
-- contract: the check that allowed only the kinds before makes way for a wider one, and the release before writes only those, safe since 0d71a1ae
ALTER TABLE trust.abuse_signals DROP CONSTRAINT abuse_signals_kind_check;
ALTER TABLE trust.abuse_signals
    ADD CONSTRAINT abuse_signals_kind_check CHECK (kind IN ('process_name', 'process_hash', 'pool_lookup',
        'connection_drops', 'mining_pattern', 'linked_accounts', 'rents_one_host',
        'test_wrong', 'test_slow', 'no_trace', 'gpu_idle')) NOT VALID;

GRANT SELECT, INSERT, UPDATE, DELETE ON hosts.host_checks, billing.host_payout_holds, trust.test_jobs, trust.test_turns,
    trust.session_evidence, trust.evidence_due TO idleo_application;
