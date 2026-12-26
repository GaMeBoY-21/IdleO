-- A notice's third site (ADR 0058's addendum): admin, for the console's own notices, which the renter app and the host
-- site leave out. The release before writes app for them and reads any other word as app, so it works with this too.
-- contract: the check that allowed only app and host makes way for a wider one, and the release before writes only those two, safe since ee152d8f
ALTER TABLE notifications.notifications DROP CONSTRAINT notifications_site_check;
ALTER TABLE notifications.notifications
    ADD CONSTRAINT notifications_site_check CHECK (site IN ('app', 'host', 'admin')) NOT VALID;
