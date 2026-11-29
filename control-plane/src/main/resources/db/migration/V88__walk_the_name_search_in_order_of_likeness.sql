-- The console's name search (ADR 0052) walks a trigram index in order of likeness and stops at the page's last hit,
-- instead of scoring and sorting every name that's alike: a common name matches thousands of people. The GIN indexes
-- stay for the lists' "contains" filter (users) and until a later release drops the hosts' one.
CREATE INDEX users_by_name_likeness ON identity.users USING gist (display_name public.gist_trgm_ops);
CREATE INDEX hosts_by_name_likeness ON hosts.hosts USING gist (name public.gist_trgm_ops);
