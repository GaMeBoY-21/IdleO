SET lock_timeout = '10min';
CREATE UNIQUE INDEX CONCURRENTLY hosts_listing_id ON hosts.hosts (listing_id);
SET lock_timeout = '1s';
