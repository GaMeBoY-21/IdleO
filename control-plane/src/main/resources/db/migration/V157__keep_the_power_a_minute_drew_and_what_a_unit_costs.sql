-- What an owner's electricity costs them (ADR 0107): the GPU's mean power over each minute of work, for figures shown to
-- the owner and never billed on, and the price a unit they set.
alter table metering.usage_minutes add column gpu_power_w integer;

create table billing.electricity_prices (
    user_id          uuid        primary key,
    paise_per_kwh    bigint      not null check (paise_per_kwh >= 0),
    currency         text        not null check (currency ~ '^[A-Z]{3}$'),
    updated_at       timestamptz not null
);

grant select, insert, update, delete on billing.electricity_prices to idleo_application;
