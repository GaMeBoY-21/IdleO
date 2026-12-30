-- The emergency stop and planned maintenance (ADR 0107): set by the owner, on the website or on the laptop. No new job
-- while either holds; an emergency stop also ends what's running.
alter table hosts.hosts
    add column emergency_stopped_at timestamptz,
    add column maintenance_from timestamptz,
    add column maintenance_until timestamptz;

alter table hosts.hosts
    add constraint maintenance_ends_after_it_starts
        check (maintenance_until is null or (maintenance_from is not null and maintenance_until > maintenance_from))
        not valid;
