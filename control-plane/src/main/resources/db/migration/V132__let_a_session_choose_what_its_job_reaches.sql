-- What a session's job reaches on the internet (ADR 0081): 'packages', the default list of package and model sites, or
-- 'none', only its inputs' sites; and the names its renter added under Advanced, at most ten. Null on a session from before
-- there was a choice, which has the default list. Its inputs' sites are its inputs', so they aren't kept twice.
ALTER TABLE sessions.sessions
    ADD COLUMN internet text,
    ADD COLUMN internet_sites text[];
