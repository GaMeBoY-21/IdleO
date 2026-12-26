-- The database at the launch year's size (ADR 0065), for the load test: run as the superuser in a test cluster's database,
-- after `seed-console` (100,000 people, a million sessions, 300,000 top-ups). Made-up data, and never anywhere else.
--
--   :renters    the people the load test signs in as, load-0, load-1, …, each with credit
--   :ledger     how many ledger transactions of history (two entries each)
--   :minutes    how many usage minutes this month
--   :issuer     the sign-in server's issuer; :terms and :privacy the notices in force; :admin_token the console session's
--
-- It reads hosts.csv (idleo-swarm prepare) from the standard input of the \copy below.
\set ON_ERROR_STOP on
-- A year of data takes longer than the minute a statement has (V102).
set statement_timeout = 0;
set idle_in_transaction_session_timeout = 0;
\timing on
-- No triggers and no foreign keys while loading: each row below balances by construction, and checking ten million entries
-- one at a time would take hours. Only a superuser can do this, and only here.
set session_replication_role = replica;
set synchronous_commit = off;
set maintenance_work_mem = '256MB';

create function pg_temp.id(kind text, n bigint) returns uuid language sql immutable as
$$ select cast(overlay(overlay(md5(kind || n) placing lpad(to_hex(1764000000000 + n), 12, '0') from 1 for 12)
                       placing '7' from 13 for 1) as uuid) $$;

-- The renters: old enough for the ordinary limits, the notices accepted, both sides open, ₹5,000 of credit each.
insert into identity.users (id, status, email, email_verified, display_name, username, username_chosen_at, created_at,
                            updated_at, version)
select pg_temp.id('load-user', n), 'active', 'load-' || n || '@example.com', true, 'Load ' || n, 'load' || n,
       now() - interval '90 days', now() - interval '90 days', now(), 1
from generate_series(0, :renters - 1) n on conflict do nothing;
insert into identity.usernames (name, user_id, claimed_at)
select 'load' || n, pg_temp.id('load-user', n), now() - interval '90 days'
from generate_series(0, :renters - 1) n on conflict do nothing;
insert into identity.external_identities (id, user_id, issuer, subject, created_at, last_sign_in_at, signed_in_at)
select pg_temp.id('load-identity', n), pg_temp.id('load-user', n), :'issuer', 'load-' || n,
       now() - interval '90 days', now(), now()
from generate_series(0, :renters - 1) n on conflict do nothing;
insert into identity.notice_acceptances (id, user_id, terms_version, privacy_version, age_confirmed, accepted_at)
select pg_temp.id('load-notice', n), pg_temp.id('load-user', n), :'terms', :'privacy', true, now()
from generate_series(0, :renters - 1) n on conflict do nothing;
insert into identity.user_sides (user_id, side, unlocked_at)
select pg_temp.id('load-user', n), side, now()
from generate_series(0, :renters - 1) n, unnest(array['renting', 'hosting']) side on conflict do nothing;
insert into billing.credit_lots (id, user_id, kind, source_type, source_id, amount_paise, remaining_paise, expires_at, created_at)
select pg_temp.id('load-lot', n), pg_temp.id('load-user', n), 'free', 'credit_grant', pg_temp.id('load-grant', n),
       500000, 500000, now() + interval '80 days', now()
from generate_series(0, :renters - 1) n on conflict do nothing;
insert into billing.credit_grants (id, user_id, amount_paise, reason, granted_by, idempotency_key, txn_id, created_at)
select pg_temp.id('load-grant', n), pg_temp.id('load-user', n), 500000, 'Load test', 'load-test', 'load-' || n,
       pg_temp.id('load-txn', n), now()
from generate_series(0, :renters - 1) n on conflict do nothing;
insert into billing.ledger_entries (id, txn_id, account, owner_id, amount_paise, direction, ref_type, ref_id, created_at, lot_id)
select pg_temp.id('load-debit', n), pg_temp.id('load-txn', n), 'promotions', null, 500000, 'debit', 'credit_grant',
       pg_temp.id('load-grant', n), now(), null
from generate_series(0, :renters - 1) n
union all
select pg_temp.id('load-credit', n), pg_temp.id('load-txn', n), 'renter_wallet', pg_temp.id('load-user', n), 500000, 'credit',
       'credit_grant', pg_temp.id('load-grant', n), now(), pg_temp.id('load-lot', n)
from generate_series(0, :renters - 1) n on conflict do nothing;
insert into billing.wallets (user_id, balance_paise, reserved_paise, version, updated_at)
select pg_temp.id('load-user', n), 500000, 0, 1, now() from generate_series(0, :renters - 1) n on conflict do nothing;

-- The admin who reads the console's lists: the first renter, an Owner, with a console session already open.
insert into identity.admins (user_id, granted_by, granted_at, totp_secret, totp_confirmed_at)
values (pg_temp.id('load-user', 0), 'load-test', now(), gen_random_uuid()::text::bytea, now())
on conflict (user_id) do update set totp_secret = excluded.totp_secret, totp_confirmed_at = excluded.totp_confirmed_at;
insert into identity.admin_role_grants (user_id, role_id, granted_by, granted_at)
values (pg_temp.id('load-user', 0), 'owner', 'load-test', now()) on conflict do nothing;
delete from identity.admin_sessions where user_id = pg_temp.id('load-user', 0);
insert into identity.admin_sessions (id, user_id, identity_id, token_hash, created_at, expires_at, ends_by, factor_at, last_used_at)
values (gen_random_uuid(), pg_temp.id('load-user', 0), pg_temp.id('load-identity', 0),
        sha256(convert_to(:'admin_token', 'UTF8')), now(), now() + interval '8 hours', now() + interval '8 hours', now(), now());

-- The fleet: each host with its certificate, GPU, price and score, two to an owner among the renters.
create temp table fleet (n int, id uuid, serial numeric, fingerprint text, gpu text, model text, vram_mb int, price int);
\copy fleet from pstdin with (format csv)
insert into hosts.hosts (id, owner_user_id, name, status, created_at, updated_at, version, gpu_temp_cap_c,
                         keep_free_gb, os)
select id, pg_temp.id('load-user', (n / 2) % :renters), 'Load laptop ' || n, 'active', now() - interval '60 days', now(), 1,
       85, 20, 'windows' from fleet;
insert into hosts.host_certificates (serial, host_id, fingerprint_sha256, not_before, not_after, created_at)
select serial, id, decode(fingerprint, 'hex'), now() - interval '1 hour', now() + interval '60 days', now() from fleet;
insert into hosts.host_gpus (host_id, gpu_uuid, model, vram_mb, driver_version, compute_capability, first_seen_at, last_reported_at)
select id, gpu, model, vram_mb, '577.00', '8.9', now(), now() from fleet;
-- The hour's price is written here: the trigger that works it out is off, like every other, while this seeds.
insert into hosts.price_listings (host_id, workload_type, price_paise_per_min, price_per_hour, created_at, updated_at)
select id, 'batch', price, price * 60, now(), now() from fleet;
insert into hosts.host_scores (host_id, reliability, bandwidth, session_score, self_test_score, penalty, sessions_finished,
                               sessions_lost, self_tests_passed, self_tests_failed, reports_upheld, flags, computed_at)
select id, 0.5 + (n % 50) / 100.0, 0.3 + (n % 70) / 100.0, 0.8, 0.9, 0, 20, 1, 5, 0, 0, 0, now() from fleet;

-- A year of money: a session's charge, the renter's wallet to a host, spread over the year and over the seeded people.
insert into billing.ledger_entries (id, txn_id, account, owner_id, amount_paise, direction, ref_type, ref_id, created_at)
select pg_temp.id(case side when 0 then 'past-debit' else 'past-credit' end, i), pg_temp.id('past-txn', i),
       case side when 0 then 'renter_wallet' else 'host_payable' end,
       case side when 0 then pg_temp.id('load-user', i % :renters) else fleet.id end,
       100 + i % 900, case side when 0 then 'debit' else 'credit' end, 'session_settlement',
       pg_temp.id('past-session', i / 10), now() - (i % 365) * interval '1 day' - (i % 86400) * interval '1 second'
from generate_series(0, :ledger - 1) i
cross join generate_series(0, 1) side
join fleet on fleet.n = i % (select count(*) from fleet)
on conflict do nothing;

-- This month's minutes: an hour a session.
select metering.ensure_usage_partition(date_trunc('month', now())::date);
insert into metering.usage_minutes (session_id, minute_index, minute_at, agent_reported, agent_attempt, gpu_seconds, avg_util_pct,
                                    lease_alive, lease_checked, lease_attempt, billed)
select pg_temp.id('past-session', n / 60), n % 60,
       date_trunc('month', now() at time zone 'utc') at time zone 'utc' + (n % 400) * interval '1 minute',
       true, 1, 60, 80, true, true, 1, true
from generate_series(0, :minutes - 1) n on conflict do nothing;
insert into notifications.notifications (id, user_id, kind, dedupe_key, title, body, link, created_at, in_app, read_at, email_wanted)
select pg_temp.id('load-notice', n), pg_temp.id('load-user', n % :renters), 'session-completed', 'past-' || n, 'A session finished',
       'It cost ₹3.60.', '/sessions/', now() - (n % 90) * interval '1 day', true, now(), false
from generate_series(0, :renters * 40 - 1) n on conflict do nothing;
set session_replication_role = default;
-- A year's data has been vacuumed all along: without it no read is answered from an index alone, and the database starts on
-- seven gigabytes in the middle of the measurement.
vacuum analyze;
