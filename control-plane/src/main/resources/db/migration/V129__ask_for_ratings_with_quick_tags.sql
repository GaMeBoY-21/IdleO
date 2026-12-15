-- Ratings asked for and worth something to the host (ADR 0028's addendum): quick tags on a rating, a renter's "Not now",
-- the one reminder email, what each host's renters say over 90 days, and the host-quality queue (ADR 0053).

-- The quick tags a renter tapped on a rating: good ones for 4 or 5 stars, problems for 1 to 3. Which tags exist and
-- which kind each is are trust's RatingTag; the check only keeps out a word nothing reads. A tag is the rating's, and
-- goes with it.
CREATE TABLE trust.rating_tags (
    session_id uuid NOT NULL REFERENCES trust.ratings (session_id) ON DELETE CASCADE,
    tag        text NOT NULL CHECK (tag IN ('fast', 'stable', 'started-quickly', 'as-described',
                                            'slow', 'disconnected', 'slow-to-start', 'not-as-described')),
    tagged_at  timestamptz NOT NULL,
    PRIMARY KEY (session_id, tag)
);
-- The 7-day look for 3 problem tags of one kind on one host.
CREATE INDEX rating_tags_by_time ON trust.rating_tags (tagged_at);

-- "Not now" on Home's ask: kept here, so it stays hidden on every device, and no reminder follows it.
CREATE TABLE trust.rating_dismissals (
    session_id   uuid        PRIMARY KEY REFERENCES trust.ended_sessions (session_id),
    renter_id    uuid        NOT NULL,
    dismissed_at timestamptz NOT NULL
);
CREATE INDEX rating_dismissals_by_renter ON trust.rating_dismissals (renter_id);

-- The one reminder a session gets, and the day's one a renter gets.
CREATE TABLE trust.rating_reminders (
    session_id uuid        PRIMARY KEY REFERENCES trust.ended_sessions (session_id),
    renter_id  uuid        NOT NULL,
    sent_at    timestamptz NOT NULL
);
CREATE INDEX rating_reminders_by_renter ON trust.rating_reminders (renter_id, sent_at);

-- What a host's renters said, worked out with its average once a day: how many gave each number of stars, and how many
-- tapped each tag, every count rounded down to a multiple of 5. A star row or a tag is kept only once it's at least 5.
CREATE TABLE trust.host_rating_stars (
    host_id        uuid     NOT NULL REFERENCES trust.host_ratings (host_id) ON DELETE CASCADE,
    stars          smallint NOT NULL CHECK (stars BETWEEN 1 AND 5),
    count_at_least integer  NOT NULL CHECK (count_at_least >= 5 AND count_at_least % 5 = 0),
    PRIMARY KEY (host_id, stars)
);
CREATE TABLE trust.host_rating_tags (
    host_id        uuid    NOT NULL REFERENCES trust.host_ratings (host_id) ON DELETE CASCADE,
    tag            text    NOT NULL,
    count_at_least integer NOT NULL CHECK (count_at_least >= 5 AND count_at_least % 5 = 0),
    PRIMARY KEY (host_id, tag)
);

-- A host whose renters say something is wrong, for an admin to look at (ADR 0053): open until an admin closes it from
-- the inbox, having warned, paused or reviewed the host from its record. At most one open a host.
CREATE TABLE trust.host_quality_items (
    id          uuid        PRIMARY KEY,
    host_id     uuid        NOT NULL,
    reason      text        NOT NULL CHECK (reason IN ('low-average', 'problem-tags')),
    detail      text        NOT NULL,
    opened_at   timestamptz NOT NULL,
    closed_at   timestamptz,
    closed_by   uuid,
    close_note  text,
    CONSTRAINT host_quality_items_closed CHECK ((closed_at IS NULL) = (closed_by IS NULL))
);
CREATE UNIQUE INDEX host_quality_items_one_open ON trust.host_quality_items (host_id) WHERE closed_at IS NULL;

GRANT SELECT, INSERT, UPDATE, DELETE ON trust.rating_tags, trust.rating_dismissals, trust.rating_reminders,
    trust.host_rating_stars, trust.host_rating_tags, trust.host_quality_items TO idleo_application;

-- A host-quality item is due in 3 days: it waits for no one, but nothing about it is running.
INSERT INTO queues.sla_targets (sla, resolve_minutes, pauses, updated_at) VALUES ('host-quality', 4320, false, now());

-- The kill switch (ADR 0056), running: ratings already exist.
INSERT INTO flags.flags (key, paused, reason, changed_at)
VALUES ('ratings', false, 'Ratings run, as they did before the switch.', now());

-- The host score's part from ratings (ADR 0041's amendment), kept beside its other parts for the console.
-- lock: hosts.host_scores has one row a host, a few hundred at most, and the new column is empty: the check reads it in
-- well under a second.
ALTER TABLE hosts.host_scores ADD COLUMN rating_score numeric(5, 4) CHECK (rating_score BETWEEN 0 AND 1);
