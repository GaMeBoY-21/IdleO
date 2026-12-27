-- Renters see the laptops and pick one (ADR 0087).

-- A laptop's own name in the list. Random on purpose, never a UUIDv7: that one would say when the laptop joined, and nothing
-- in a listing leads back to its owner. The default gives one to every laptop added from now on, by the release before too.
ALTER TABLE hosts.hosts ADD COLUMN listing_id uuid;
ALTER TABLE hosts.hosts ALTER COLUMN listing_id SET DEFAULT gen_random_uuid();
-- lock: one row for each laptop ever added, a few dozen, and only those rows wait
UPDATE hosts.hosts SET listing_id = gen_random_uuid() WHERE listing_id IS NULL;

-- What the laptop is besides its GPUs, as its app says at each connection. Null is "Not reported": an app from before it
-- said, or a figure Windows didn't give.
CREATE TABLE hosts.machines (
    host_id       uuid        PRIMARY KEY REFERENCES hosts.hosts (id),
    cpu_name      text,
    cpu_cores     integer     CHECK (cpu_cores > 0),
    memory_mb     integer     CHECK (memory_mb > 0),
    disk_mb       integer     CHECK (disk_mb > 0),
    job_memory_mb integer     CHECK (job_memory_mb > 0),
    reported_at   timestamptz NOT NULL
);

-- How fast each GPU calculates, as its laptop's last full self-test measured it. Shown to renters only in state 'shown';
-- 'held' is far from what the model can do, or a model we have no figure for, and waits for an admin; 'hidden' is what an
-- admin decided about it.
CREATE TABLE hosts.gpu_speeds (
    host_id     uuid        NOT NULL REFERENCES hosts.hosts (id),
    gpu_uuid    text        NOT NULL,
    gflops      integer     NOT NULL CHECK (gflops > 0),
    method      smallint    NOT NULL CHECK (method > 0),
    seconds     integer     NOT NULL CHECK (seconds >= 60),
    measured_at timestamptz NOT NULL,
    state       text        NOT NULL CHECK (state IN ('shown', 'held', 'hidden')),
    why         text,
    decided_by  uuid,
    decided_at  timestamptz,
    PRIMARY KEY (host_id, gpu_uuid),
    CONSTRAINT gpu_speeds_held_says_why CHECK (state = 'shown' OR why IS NOT NULL)
);
CREATE INDEX gpu_speeds_held ON hosts.gpu_speeds (measured_at) WHERE state = 'held';

-- The laptop a renter picked, null for a booking that let us choose; its GPU and the memory of it, which another must have to take
-- the job over; and what happens if it goes offline: 'move' or 'stop'.
ALTER TABLE sessions.sessions
    ADD COLUMN picked_host_id uuid,
    ADD COLUMN picked_vram_mb integer,
    ADD COLUMN picked_gpu text,
    ADD COLUMN if_lost text;

-- "Tell me when one is free": one wish a person, told once.
CREATE TABLE scheduling.gpu_waits (
    user_id            uuid        PRIMARY KEY,
    vram_mb            integer     NOT NULL CHECK (vram_mb > 0),
    max_price_per_hour bigint      CHECK (max_price_per_hour > 0),
    currency           text        NOT NULL,
    asked_at           timestamptz NOT NULL
);
CREATE INDEX gpu_waits_by_age ON scheduling.gpu_waits (asked_at);

-- Two accounts that rent from each other, already sent to the abuse queue once: who, and when.
CREATE TABLE trust.paired_rentals (
    renter_id uuid        NOT NULL,
    owner_id  uuid        NOT NULL,
    raised_at timestamptz NOT NULL,
    PRIMARY KEY (renter_id, owner_id)
);
CREATE INDEX paired_rentals_by_owner ON trust.paired_rentals (owner_id);
CREATE INDEX paired_rentals_by_age ON trust.paired_rentals (raised_at);

-- Two more kinds of signal, for such a pair: the two share a payout detail or a device, or rent mostly to each other.
-- contract: the check that allowed only the kinds a host reports makes way for a wider one, and the release before writes only those, safe since 8b2a1f34
ALTER TABLE trust.abuse_signals DROP CONSTRAINT abuse_signals_kind_check;
ALTER TABLE trust.abuse_signals
    ADD CONSTRAINT abuse_signals_kind_check CHECK (kind IN ('process_name', 'process_hash', 'pool_lookup',
        'connection_drops', 'mining_pattern', 'linked_accounts', 'rents_one_host')) NOT VALID;

GRANT SELECT, INSERT, UPDATE, DELETE ON hosts.machines, hosts.gpu_speeds, scheduling.gpu_waits, trust.paired_rentals TO idleo_application;
