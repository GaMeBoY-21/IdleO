-- Our own test machine (ADR 0069), which proves a deployment end to end with a simulated GPU: the one account whose jobs it
-- may run. Null for every real host, which is all of them but the smoke test's.
ALTER TABLE hosts.hosts ADD COLUMN test_renter_id uuid;
