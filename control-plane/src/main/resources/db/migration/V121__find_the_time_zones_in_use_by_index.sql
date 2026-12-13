-- The time zones people are in (AccountProfiles.zones, for each zone's weekly earnings): a read of every account on each
-- turn, 32 ms at a launch year's 100,000 (the load test's statements, 2026-12-09). With this index it's a step down the
-- index for each zone in use, however many people there are.
CREATE INDEX users_by_time_zone ON identity.users (time_zone);
