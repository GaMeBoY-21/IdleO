-- A missed booking's hour is worked out from when it asked, in its reader's time zone (ADR 0066). The release before writes and
-- reads India's hour here, so until it's gone the database fills it in.
ALTER TABLE sessions.unmet_bookings
    ALTER COLUMN asked_hour SET DEFAULT extract(hour FROM now() AT TIME ZONE 'Asia/Kolkata')::int;
