-- How each laptop is doing (ADR 0107): every health measurement of a GPU, the newest being the one in force, and one
-- row a day of what the gateway saw of the laptop. Never a row a heartbeat; both are deleted after 90 days.
create table hosts.gpu_health (
    host_id               uuid        not null references hosts.hosts (id),
    gpu_uuid              text        not null,
    measured_at           timestamptz not null,
    first_minute_gflops   integer     not null check (first_minute_gflops >= 0),
    steady_gflops         integer     not null check (steady_gflops >= 0),
    method                smallint    not null check (method > 0),
    seconds               integer     not null check (seconds >= 0),
    start_temp_c          integer     not null,
    max_temp_c            integer     not null,
    first_clock_mhz       integer     not null,
    steady_clock_mhz      integer     not null,
    power_w               integer,
    power_limit_w         integer,
    default_power_limit_w integer,
    slowed_by             text[]      not null default '{}',
    driver_version        text        not null,
    verdict               text        not null,
    primary key (host_id, gpu_uuid, measured_at)
);

create table agentgateway.health_days (
    host_id           uuid    not null,
    day               date    not null,
    temp_max_c        integer,
    temp_avg_c        integer,
    power_avg_w       integer,
    minutes_online    integer not null,
    minutes_hot       integer not null,
    times_offline     integer not null,
    sessions_lost     integer not null,
    self_tests_passed integer not null,
    self_tests_failed integer not null,
    steady_gflops     integer,
    agent_version     text,
    driver_version    text,
    primary key (host_id, day)
);
create index health_days_by_day on agentgateway.health_days (day);

grant select, insert, delete on hosts.gpu_health, agentgateway.health_days to idleo_application;
