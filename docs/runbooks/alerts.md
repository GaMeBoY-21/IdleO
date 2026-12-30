# Alerts

Every alert in `ops/alerts/` links to its section here: what it means, what to check first, and what to do. The rules are Prometheus rules, the same files in development (Prometheus in compose.yaml's observability container, which emails Mailpit) and in production (Grafana Cloud, which emails the on-call address); `docs/runbooks/monitoring.md` says how they're loaded. `severity: page` goes out at once and again every 4 hours while it lasts; `severity: digest` once a day.

Where to look, for every alert:

- **Grafana**: the Platform health, Marketplace and Fleet dashboards (`ops/grafana/dashboards/`). Locally http://localhost:3300.
- **Logs**: Grafana's Explore, Loki, `{service_name="control-plane"}`, filtered by level or `trace_id`. Every unexpected error is logged at ERROR with its trace id and the release (`service_version`).
- **Traces**: Grafana's Explore, Tempo; a log line's trace id opens its trace.
- **The server**: `docker ps`, `docker logs`, `df -h`, as `docs/runbooks/deployment.md` sets it up.

Before reopening after any restore of the database: `ops/backup/verify-ledger.sh` (docs/runbooks/backups.md).

## Control plane silent

**Means:** no meter from any control-plane instance for 3 minutes. Either every instance is down, or none can reach the OTLP endpoint. Agents carry on until their leases lapse (2 minutes for batch jobs), then checkpoint and stop; nobody is charged for minutes no lease covered.

**Check first:** the external uptime monitor (UptimeRobot, monitoring.md): if it also says `/actuator/health/liveness` is down, the control plane is down. If it says up, the problem is the path to Grafana Cloud: the control plane's log shows `Failed to export` lines.

**Do:**
- Down: on the server, `docker ps -a` and `docker logs --tail 200 <control plane>`. A start refused by `ProductionSettingsGuard` names the setting. Out of memory or disk: see [Disk](#disk). Restart it; it waits for readiness before the load balancer sends traffic.
- Up but silent: check `OTLP_ENDPOINT` and `OTLP_AUTHORIZATION` (an expired Grafana Cloud token is the usual cause), and Grafana Cloud's status page.

## API errors

**Means:** API requests (health probes and the scanner's internal API not counted) are answering with a 5xx fast enough to spend the month's error budget early (ADR 0076: 99.9% answer without one). ApiErrorBudgetBurning pages when 2% of the budget went in the last hour, or 5% in the last six, and it's still going; ApiErrorBudgetDraining is a digest when three days' errors would spend more than the month's. docs/reference/service-levels.md says how much is left.

**Check first:** Platform health, "Server errors by route": one route or all of them? Then Loki, `{service_name="control-plane"} | json | log_level="ERROR"` (or `level="ERROR"`), for the exception.

**Do:**
- All routes, with "Readiness and storage" showing `db` at 0: see [Database](#database). Storage's failures are 503s with their own alert: see [Storage unreachable](#storage-unreachable).
- One route since a deployment: roll the deployment back, then fix.
- 503s with Hikari "waiting" above zero: the pool is exhausted; see [Database](#database).

## Slow API

**Means:** more API requests than the budget allows take over a second (ADR 0076: 99% answer within 1 s; event streams, health probes and the internal API not counted). ApiLatencyBudgetBurning pages on a fast burn, ApiLatencyBudgetDraining is the three-day digest, as for [API errors](#api-errors).

**Check first:** Platform health, "Slowest routes, p95", and "Database pool" (waiting connections) and "CPU". A slow trace in Tempo shows where the time went.

**Do:** a database query: find it in the trace, check its plan (`EXPLAIN ANALYZE`) against the indexes in the migrations. CPU at the limit: one instance is too small; add one or a bigger server (going-online.md, "Changing the server"). Valkey slow: see Platform health, "Valkey command latency"; requests carry on without Valkey, but slowly if it hangs (its timeout is 1 s).

## Server memory

**Means:** nine tenths of the server's memory is in use and can't be given to anything new, for 10 minutes (`server_memory_used`, read from `/proc/meminfo`). The next pod to start waits, or the kernel kills one.

**Check first:** `scripts/go-online/cluster.sh kubectl top pods -A` for which grew, and `scripts/go-online/cluster.sh kubectl get pods -A` for any `OOMKilled` or `Pending`.

**Do:** a control plane or scanner that grew after a release: revert its "deploy" commit (docs/runbooks/deploying.md). Grown with the load: the server is too small; the sizes and what the next one costs are in docs/reference/service-levels.md. Never delete the database's pod to make room.

## Server processor

**Means:** every processor on the server has been busy for a quarter of an hour (`server_cpu_busy`, from `/proc/stat`): requests slow down and leases are renewed late.

**Check first:** `scripts/go-online/cluster.sh kubectl top pods -A`, then the Platform health dashboard for requests and errors over the same time.

**Do:** a flood of requests is the gateway's rate limits and Cloudflare's to hold (docs/runbooks/going-online.md). One pod spinning: delete that pod and keep its log for the cause. Real load: a bigger server.

## Network errors

**Means:** more than one TCP segment in twenty an instance sends has to be sent again (`server_network_retransmitted`): packets are being lost. Agents drop, calls to storage and providers time out.

**Check first:** whether **Agents dropped**, **Storage unreachable** or **Outside service paused** fired too, and the server provider's status page.

**Do:** nothing of ours fixes lost packets. If it lasts, open a ticket with the server's provider with the times; turn on maintenance mode if sessions are failing (docs/runbooks/flags.md).

## Container restarting

**Means:** a container started again more than three times in an hour (`kube_pod_container_status_restarts_total`, from kube-state-metrics).

**Check first:** `scripts/go-online/cluster.sh kubectl -n <namespace> describe pod <pod>` for the last state's reason (`OOMKilled`, `Error`, a failed probe), then `... logs <pod> -c <container> --previous`.

**Do:** after a release, revert its "deploy" commit. `OOMKilled`: raise that container's memory limit in the chart or find the leak. A vendor's component (Flux, Kyverno, CloudNativePG): check its release notes against the version pinned in `deploy/`.

## Disk

**Means:** the server's disk is over 80% full. The database lives on the same disk; PostgreSQL stops accepting writes when it fills.

**Check first:** `df -h` and `du -sh /var/lib/docker/* | sort -h`. WAL piling up because archiving is failing shows as a large `pg_wal` (see [No backup](#no-backup)).

**Do:** `docker system prune` for old images and stopped containers; rotate container logs (Docker's `max-size`); if `pg_wal` is large, fix archiving first and the WAL clears itself. Otherwise grow the server's disk (going-online.md, "Changing the server").

## Database

Three alerts share this section.

**DatabasePoolBusy means:** more than 80% of the control plane's connection pool in use for 5 minutes: requests are about to wait for a connection.

**DatabaseUnreachable means:** readiness's database check has failed for a minute on an instance; it takes no traffic until the database answers.

**DatabasePoolerWaiting means:** transactions have waited more than 2 seconds for one of PostgreSQL's connections at the pooler (ADR 0065), for 5 minutes. All 20 of a pooler's are in use: a slow statement, or a transaction left open while something else is waited for.

**Check first:** Platform health, "Database pool" and "Readiness". On the server: `docker logs --tail 100 <postgres>`, and `select state, count(*) from pg_stat_activity group by 1` for connections stuck `idle in transaction`.

**Do:**
- Unreachable: is the container running and the disk not full? Restart PostgreSQL if it crashed; if its data is damaged, restore (docs/runbooks/backups.md) and run `ops/backup/verify-ledger.sh` before reopening.
- Pool busy: a slow query or a burst. Find long-running queries (`select pid, now() - query_start, query from pg_stat_activity where state <> 'idle' order by 2 desc`), and end one with `pg_cancel_backend(pid)` only if it's safe. Raise the pool size only with the database's `max_connections` in mind.
- Pooler waiting: the same queries, on the primary. More connections (`database.pooler.parameters.default_pool_size`) only help if the database's CPU is idle meanwhile (capacity.md).

## Storage unreachable

**Means:** the control plane hasn't reached the sessions' object storage (R2) for 5 minutes. It isn't part of readiness, so instances keep serving: sessions run on (their agents hold their own storage grants until those expire, within the hour), leases renew and money settles. But nothing can be uploaded, no output downloaded and no log read; those calls answer `storage-unavailable` (503), and the app says so in plain words. Checkpoints and outputs written meanwhile are found once storage is back.

**Check first:** Cloudflare's status page for R2; Platform health, "Readiness and storage"; the control plane's log, `Object storage can't be reached`.

**Do:** an R2 outage: nothing to do but wait, and say so to renters if it lasts. Our side: the storage key (`SESSIONS_STORAGE_ACCESS_KEY_ID`, `_SECRET_ACCESS_KEY`) rotated or revoked, or the bucket renamed (docs/runbooks/object-storage.md). Once it answers, the alert resolves within two minutes.

## Outside service paused

**Means:** a service outside the cluster (the alert's `service`) failed five calls in a row on every instance, and has gone on failing for 10 minutes. A service that takes the connection and never answers fails the same way: each call ends at its timeout (10 s for Razorpay, RazorpayX and the relay's answers), so this fires as for one that refuses, about a minute later (ADR 0072, the hang drills). Calls to it are held back for 15 seconds at a time, then tried by one call, so its trouble stays its own (ADR 0065). What stops:
- `razorpay`: top-ups and refunds. A payment already made is credited when its webhook or the sweep reaches us.
- `razorpayx`: UPI checks and payouts. A payout whose fate isn't known is asked about again, never sent twice.
- `storage-credentials`: sessions starting. Each waits, queued, and starts once credentials can be made; after 3 minutes it ends without a charge.
- `mail`: every email. Notices are in the app at once, and their emails are tried again for about two hours (email.md).
- `sign-in-provider`: deleting the sign-in of an erased account, which is tried again. Signing in doesn't use it.

**Check first:** the service's own status page; the control plane's log for its name ("no whole answer from" means it hung rather than refused); `outside_calls_total` by `outcome`.

**Do:** their outage: nothing but wait, and pause top-ups or payouts (stop-the-bleeding.md) if people are being misled. Ours: a key rotated or revoked (secrets.md), or an egress rule (network-rules.md). It resolves by itself with the first call that succeeds.

## Sign-in keys stale

**Means:** for an hour, fetching the sign-in provider's public keys (the alert's `issuer`) has failed, and sign-in has gone on with the keys it fetched last (ProviderKeys, ADR 0072). Nobody notices yet. Those keys are used for a day after the last fetch that worked; after that every sign-in is refused, and a key the provider adds meanwhile isn't known, so a token signed with it is refused at once.

**Check first:** the provider's status page (Firebase: status.firebase.google.com); the control plane's log for "JWK"; `signin_keys_stale_total` by `issuer`. Whether the server can reach the provider at all: `scripts/go-online/cluster.sh kubectl -n idleo exec deploy/idleo-control-plane -- wget -qO- <issuer>/.well-known/openid-configuration`.

**Do:** their outage: wait, and say so on the status page if it nears a day. Ours: an egress rule (network-rules.md) or DNS. It resolves by itself with the first fetch that works.

## Agents waiting to connect

**Means:** agents have been queueing to connect for 10 minutes without a break (`agents_connect_waiting`). Each instance connects 4 at a time, so that the fleet coming back after an outage doesn't take the API's database connections (ADR 0065). That clears in a minute or two. Not clearing means connecting is slow, or agents are dropping as fast as they connect.

**Check first:** `agents_connected` (climbing, or going up and down); `agents_streams_closed_total` by `reason`; the database's load and slowest statements (capacity.md).

**Do:** climbing: wait. Up and down: the reason says why (`busy` is this queue's own limit, `replaced` is two agents with one identity). A slow database: capacity.md.

## Certificates

**Means:** a certificate is near its end, each with the warning its renewal needs: the agents' root a year, its intermediate 45 days (`hosts_ca_certificate_expiry_seconds`), a certificate the control plane serves 14 days (`ssl_chain_expiry_seconds`, the agents' gRPC port). Once one expires, no agent can connect or enrol.

**Check first:** which one: the alert's `certificate` label (`root`, `intermediate`, or a bundle's certificate).

**Do:** a server certificate: `scripts/go-online/certificates.sh renew`; the intermediate: `certificates.sh rotate` (certificate-authority.md, step 5); then `scripts/go-online/secrets.sh`, commit and push. Laptops keep their own certificates (30 days, renewed after 20) and trust the root, so a new intermediate under the same root changes nothing for them.

## GPU wait budget

**Means:** more sessions than the budget allows waited over 2 minutes from booking to a host taking them, counting only those booked while a matching host was free (ADR 0076: 95% within 2 minutes, `sessions.time-to-gpu{host_free="true"}`). GpuWaitBudgetBurning pages on a fast burn (with at least 5 sessions in the hour, or 10 in six); GpuWaitBudgetDraining is the three-day digest. Bookings that never reached a GPU aren't in it: [Sessions failing](#sessions-failing) counts those.

**Check first:** the Fleet dashboard: how many hosts are online and free, and the matcher's outcomes (`scheduling_match_outcome_total`, `scheduling_no_host_free_total`). Then a slow session's trace from booking to the host's answer, and the admin console's session timeline: did offers go unanswered, or did no host fit?

**Do:**
- A host was free at booking, so it isn't supply: the offer went out and the host was slow to take it, or declined and the next one was. The session timeline in the console shows each offer and its answer.
- Offers sent but unanswered: the agents' streams, see [Agents dropped](#agents-dropped), and the agent gateway's log around the offers' times for their replies.
- The matcher slow (`scheduling_match_duration_seconds`): its query plan, as for [Slow API](#slow-api).

## Sessions failing

**Means:** more than 20% of the sessions that ended in the last hour failed, with at least 5 ended.

**Check first:** Marketplace, "Failed and stopped, by reason". The reason is the code in `api/endings.json`. One code dominating says what kind: `start_timeout` or `image_pull_failed` is hosts or the image registry; `outputs_upload_failed` or `storage_failed` is storage; `job_failed` or `oom_killed` alone is usually renters' own code.

**Do:**
- Storage codes: R2's status, and readiness's `storage` component.
- One host behind most failures: `/admin/` → Hosts, suspend it (`suspend-host`, docs/runbooks/hosts.md) while you find out.
- All hosts, since an agent release: see [Releases](#releases).
- Renters' own failures: nothing to fix on our side; watch it doesn't come from one template.

## Sessions stuck

**Means:** sessions have sat in one state long past its own limit (`sessions_stuck`): the job that should move them on has stopped or keeps failing. A renter sees a session that never starts or never ends, and its credit stays held.

**Check first:** which state, then the control plane's log for that sweep's warnings (`BookingJobs`, `ProvisioningTimeouts`, `HostLosses`):

```sql
select id, state, state_changed_at, host_id, attempt from sessions.sessions
where state in ('REQUESTED', 'MATCHED', 'PROVISIONING', 'HOST_LOST', 'FINISHING')
  and state_changed_at < now() - interval '30 minutes'
order by state_changed_at;
```

**Do:** fix what stops the sweep (a restart of the control plane restarts every sweep); it then moves the session on and releases its hold. The console's Force stop is only for running sessions, so a session still stuck after that needs a code fix: tell its renter, and never edit its row.

## Email failing

**Means:** the mail provider refused more than 5 emails in 15 minutes. Messages stay in the app and the events are retried, so mail goes out once it works.

**Check first:** the control plane's log, `The mail server didn't take the email`, for the provider's reply; the provider's dashboard (Resend's Logs).

**Do:** an authentication error: `MAIL_USERNAME` and `MAIL_PASSWORD` (Resend's API key) were rotated or revoked. A sending limit: Resend's free plan stops at 100 emails a day (docs/runbooks/email.md); move to a paid plan. A domain error: the DNS records in docs/runbooks/email.md.

## Notices stopped

**Means:** a task that sends notices on a timer (the alert's `task`) hasn't finished on any instance for 6 hours. `weekly-earnings` tells owners what their machines earned, from Monday 9 am where they are; `outputs-warning` tells renters 3 days before a session's outputs are deleted; `broadcasts` sends the notices admins schedule. Nothing is lost yet: each carries on from where they stopped. But outputs are still deleted on time, so a renter could lose files without a warning.

**Check first:** Loki, `{service_name="control-plane"} |= "it carries on at the next turn"` or `|= "Warning renters about outputs"`: each failed turn logs its error. `jobs_one_at_a_time_total` with `outcome="skipped"` climbing and none `ran` means one instance holds the task's lock and is stuck.

**Do:** fix what the error says (most often the database). For a stuck lock, restart the instance whose log says `Scheduled job ... took`. If `outputs-warning` was down for more than 2 days, pause the deletion until it has caught up: set `RETENTION_PERIODS_OUTPUTS` a few days longer, then put it back.

## Outside lists stale

**Means:** something we read from outside every day (the alert's `task`) hasn't been read for 12 hours. `exchange-rates` is the European Central Bank's reference rates; `sanctions-lists` is the OFAC, UN and EU lists. Nothing breaks at once: the last ones stay in use. Rates older than a week convert nothing, so from then only bookings within one currency are taken.

**Check first:** Loki, `{service_name="control-plane"} |= "couldn't be read"`: the line says which one and why. `outside_paused` is 1 for a service that keeps failing.

**Do:** open the address in a browser (`billing.exchange-rates.url`, `markets.sanctions.*-url` in application.yaml). If the publisher moved the file, set the new address in the environment (`EXCHANGE_RATES_URL`, `SANCTIONS_OFAC_URL`, `SANCTIONS_UN_URL`, `SANCTIONS_EU_URL`). If it's down, wait: it's tried again every hour.

## Agents dropped

**Means:** more than half the connected agents disconnected within 5 minutes, from at least 4. One home connection dropping is that host's business; half the fleet at once is ours: the control plane, its network or the load balancer.

**Check first:** Fleet, "Agents connected" by instance (one instance's agents, or all?), and "Streams closed, by reason". The control plane's log around the drop.

**Do:** one instance: restart it; agents reconnect to another within seconds. All instances: the load balancer's TCP pass-through on 443, the server certificate (see [Certificates](#certificates)), or a deployment that changed the gRPC port. Running jobs keep their leases for 2 minutes; after that they checkpoint and stop, and resume when their host returns.

## Releases

**Means:** of the hosts that reported on an agent version, more than 10% rolled it back: the version fails its own self-test or its 5-minute trial on real machines.

**Check first:** Fleet, "Update results by version", and the admin console's update results for that version (`hosts.update_results.detail` says why each rolled back).

**Do:** stop the rollout at once: publish the manifest again with `--rollout 0` for that version (`scripts/release/publish.sh --manifest-only`, ADR 0034). Hosts that rolled back stay on the old version and are never offered that one again. Fix, then release a new version.

## Host minimums out of date

**Means:** the list of the oldest Windows and NVIDIA drivers a laptop may host on (ADR 0092) is more than 45 days old: its version is a date, and a Windows security release comes every month. Laptops aren't stopped by this; they may be hosting without fixes we haven't asked for yet.

**Check first:** the vendors' own advisories since that date: docs/runbooks/host-minimums.md names the pages.

**Do:** docs/runbooks/host-minimums.md. If nothing newer matters, raise the version to today and publish it: the date says somebody looked.

## Test jobs stuck

**Means:** a laptop an admin approved more than a day ago still waits for our first test job on it (ADR 0093), so no renter can use it.

**Check first:** `select * from trust.test_turns where refusal is not null`: the last reason a booking was refused. The usual ones are the test account out of credit, the day's cap spent (`trust.test-jobs.daily-cap`), or the laptop offline, paused or inside its owner's private hours.

**Do:** docs/runbooks/test-jobs.md. A laptop that has to open today: activate it a second time in the console, which opens it without a test.

## No backup

**Means:** ./start.sh's development stack (WAL-G, ADR 0036): no full backup there has finished in 26 hours, its WAL archiving is more than 10 minutes behind, or the control plane can't read its backup bucket. `scripts/ops/alert-drill.sh` proves the alert. The cluster's database (staging and production) has its own alerts, below: there the control plane watches no bucket (`backups.held-by` is `cloudnative-pg`), so this one never fires there.

**Check first:** `docker logs <the stack's postgres container> 2>&1 | grep -i archive`, which logs each failed `wal-g wal-push`, and `logs/backup.log`.

**Do:** take a full backup by hand (`ops/backup/backup-now.sh`) and watch the alert clear; the usual causes are the stack's MinIO not running or the development backup key missing (`ops/backup/dev-key.sh` makes it).

## Database standby behind

**Means:** the database's standby (CloudNativePG, ADR 0047) is more than 30 seconds behind the primary for 2 minutes, or no standby has streamed from the primary for 2 minutes. A failover now would wait for it, or there's nothing to fail over to: one more loss is an outage.

**Check first:** `kubectl -n idleo get cluster idleo-database` (instances ready) and Platform health's database row. Is the standby's pod running (`kubectl -n idleo get pods -l cnpg.io/cluster=idleo-database`)? Its log says why it isn't streaming.

**Do:** docs/runbooks/database.md. A standby that can't follow is rebuilt by the operator; one stuck pending wants memory or disk on the node. While it's away, commits don't wait for it (`dataDurability: preferred`), so nothing stops, but nothing is spare.

## Database archiving failing

**Means:** the database's WAL isn't reaching the backups: the last attempt failed, or more than 5 segments wait. Point-in-time recovery stops at the last segment archived, and the waiting ones fill the primary's disk.

**Check first:** the plugin's log on the primary: `kubectl -n idleo logs <primary> -c plugin-barman-cloud --tail=50`, and Platform health's "WAL waiting to be archived".

**Do:** docs/runbooks/database.md, "When WAL archiving stops". Never turn archiving off to free the disk.

## Database no base backup

**Means:** CloudNativePG says no base backup of the database has finished in 26 hours (one runs daily at 03:00 India time), or its newest scheduled one failed: the Barman Cloud plugin's own report, the Cluster's last successful backup and the ScheduledBackup's last attempt. It's production's only backup watch; the control plane watches no bucket in the cluster. Restores replay WAL from the last one, so they get slower, and if it's the storage, the WAL isn't going either.

**Check first:** `kubectl -n idleo get cluster idleo-database -o jsonpath='{.status.lastSuccessfulBackup}'`, `kubectl -n idleo get scheduledbackup` (its last schedule) and `kubectl -n idleo get backups --sort-by=.metadata.creationTimestamp | tail -3`: the last one's phase and error.

**Do:** docs/runbooks/backups.md, "When a backup fails"; then take one by hand and watch the alert clear.

## Database failover

**Means:** the database's standby was promoted in the last 15 minutes (its timeline moved on): the primary went, and the cluster healed itself. A digest, not a page.

**Check first:** `kubectl -n idleo get cluster idleo-database`: healthy, 2 ready, and which is primary.

**Do:** docs/runbooks/database.md, "A failover": find out why the old primary went, and check the standby streams again and archiving carries on.

## Database health

Five alerts share this section, each from the database's own queries (the chart's `idleo-database-monitoring`, read by CloudNativePG on each instance).

**DatabaseConnectionsNearLimit means:** an instance has more than 85% of the connections an ordinary user may open in use, for 5 minutes. The next are refused: the pooler's, a control plane's direct ones, the migration Job and operator commands.

**DatabaseLongTransaction means:** a transaction has been open for more than 5 minutes, for 5 more. Autovacuum can't clear any row it might still see, and a migration that needs a lock its tables hold waits, with every statement after it queued behind.

**DatabaseLockQueue means:** more than 5 connections have been queued behind another's lock for 2 minutes: writes stall behind one holder.

**DatabaseTransactionIdsAging means:** a database is more than a billion transactions from its last freeze, for an hour. Autovacuum freezes at 200 million by itself, so something stops it; PostgreSQL refuses writes near 2.1 billion.

**DatabaseDeadRowsPiling means (a digest):** a table has been more than a fifth dead rows, and over 100,000, for 6 hours: autovacuum isn't keeping up with it, so its reads slow and it grows.

**Check first,** on the primary (`scripts/k8s/ops.sh` or `kubectl -n idleo exec -it <primary> -- psql controlplane`):
- Who holds what: `select pid, usename, application_name, state, now() - xact_start as open_for, wait_event_type, left(query, 80) from pg_stat_activity where backend_type = 'client backend' order by xact_start nulls last;`
- Who blocks whom: `select pid, pg_blocking_pids(pid), now() - query_start, left(query, 80) from pg_stat_activity where cardinality(pg_blocking_pids(pid)) > 0;`
- Freezing: `select datname, age(datfrozenxid) from pg_database;`, then the replication slots (`select slot_name, active, xmin, catalog_xmin from pg_replication_slots;`) and prepared transactions (`select * from pg_prepared_xacts;`): each holds the horizon back like a long transaction.
- Dead rows: `select schemaname, relname, n_live_tup, n_dead_tup, last_autovacuum, autovacuum_count from pg_stat_user_tables order by n_dead_tup desc limit 10;`

**Do:**
- A long or blocking transaction: if it's an operator command or a person's session, end it (`select pg_terminate_backend(pid)`); if it's the control plane's, its trace says which job, and the job is the bug (no transaction waits on something outside the database, ADR 0072). Ending one is safe: it rolls back, and every write we make is idempotent.
- A migration that met it: it waits a second at most and fails, and the Job tries again; the release waits, the one before serves on (ADR 0074). Clear the holder; deploying.md, "Locks a migration takes", says how to run a failed upgrade again.
- Connections near the limit: the pooler's are counted (database.md, "The pooler"); a control plane holding more than its share means a job holds connections while it waits. Never raise `max_connections` past what the instance's memory holds (capacity.md).
- Transaction IDs: clear whatever holds the horizon (above), then `vacuum (freeze, verbose)` the oldest tables (`select relname, age(relfrozenxid) from pg_class where relkind = 'r' order by 2 desc limit 10;`) and watch the age fall.
- Dead rows: a horizon held (above) first. If nothing holds it, the table changes faster than autovacuum's default pace: give it its own (`alter table <t> set (autovacuum_vacuum_scale_factor = 0.02)`) in a migration, and `vacuum (verbose) <t>` once by hand. Index bloat follows table bloat: `reindex index concurrently <index>` clears it without a lock that stops writes.

## Browser errors

**Means:** more than 10 JavaScript errors in 15 minutes from one release of the app or the website: something it shipped breaks for visitors.

**Check first:** Loki, `{service_name="control-plane"} |= "JavaScript error"`: the message, the source file and line (resolved from the build's source maps) and the route. One route or all? Since the release in the alert?

**Do:** a new release: roll the web app or website back to the previous build, then fix. An old release still in someone's browser tab: it ends when they reload; nothing to do unless it's many.

## Browser policy refusing

**Means:** a page's security policy (`web/src/security/headers.ts`) refused something: more than 10 times in an hour on a site, or once on the admin site. The page went on without it. Either a release loads something its own policy doesn't allow, or someone got something into a page that shouldn't be there and the policy stopped it.

**Check first:** Loki, `{service_name="control-plane"} |= "The security policy refused"`: the route, the directive, and what was blocked (its origin, `inline`, or `trusted-types-sink`: a plain string on its way to becoming code or markup). Did it begin with a release?

**Do:**
- With a release, the same thing on every visit: ours. Fix what loads it, or allow its origin in `headers.ts` if it belongs there.
- Without one, or `inline` or `trusted-types-sink` on the admin site: treat it as an attempt. Find what that page shows that a person wrote (a name, a message, a note), keep it, and follow breach.md if anyone's session may have been used.
- One visitor, an origin nobody knows: usually something on their own machine.

## Slow page

**Means:** a route's 75th-percentile largest contentful paint from real visits has been above 2.5 s over a day, from at least 20 visits, on phones or laptops. A digest, not a page.

**Check first:** Platform health, "Real visitors": since a release, or always? TTFB high too means the server or the network; TTFB fine means the page itself.

**Do:** measure the route on Lighthouse's mobile profile (`E2E_LIGHTHOUSE_MEASURE=simulate scripts/e2e/agent-online.sh --web`, web/README.md "Measuring Lighthouse") and compare with the budgets in CLAUDE.md. Never loosen a budget without the product owner's say.

## Events failing permanently

**Means:** an event between modules (ADR 0015) failed at every try: its listener threw 8 times over about two hours (EventPublicationRetry), and it's now left alone instead of being retried forever. Whatever that listener does hasn't happened: a charge settled, a host's score kept, an email sent.

**Check first:** which listener and why:

```sql
select id, listener_id, event_type, publication_date, completion_attempts, serialized_event
from modulith.event_publication
where completion_date is null and completion_attempts >= 8;
```

Then Loki, `{service_name="control-plane"} |= "Invocation of listener"` with the listener's name, for the exception each try logged.

**Do:** fix the cause: a deployment, a dependency, or data the listener didn't expect, which may need a code fix. Then hand the event back to its retries by setting `completion_attempts = 0` on its row; it's tried again within the next minute. An event that should never have been made (its subject is gone) can be deleted, once you've checked that nothing it would have done is still owed.

## Canary failed

**Means:** a release of the control plane failed one of its canary's checks and Flagger rolled it back by itself (ADR 0046): more than 1% of the canary's API requests answered 5xx, their 95th percentile took over 800 ms, or the session-start success rate fell more than 10 points below the hour before. All traffic went back to the release before at once; that release is still serving, and the database already has the new release's migrations, which it works with (expand and contract). Git still asks for the failed release.

**Check first:** what failed and when: `kubectl -n idleo describe canary idleo-control-plane` (its events name the check and its value) and Flagger's log (`kubectl -n flagger-system logs deploy/flagger --since=1h`). The canary's own log, if its pod is still there, or the failed release's commit status on GitHub, which Flux set to failed. A latency or error failure caused by something outside the release (a slow database, Valkey down) shows in the primary's meters too.

**Do:** revert the release's commit (docs/runbooks/deploying.md, "Rolling back"), so git asks for what runs again and the alert clears with the next release; then fix the cause and release again. If the failure was outside the release, fix that and release it again unchanged: re-run the images workflow's deploy job for that commit, or push the next change, which deploys both environments. Never edit the cluster by hand to push the release through.

## Nightly scan failing

**Means:** last night's scan of what is deployed (ADR 0048; `.github/workflows/scan.yml`) found something it doesn't accept: a fixable CRITICAL or HIGH vulnerability in an image staging or production runs (ours, at the digests `release.yaml` pins, or a vendor's), an accepted one whose entry in `scripts/images/trivyignore.yaml` has expired, or a CRITICAL or HIGH misconfiguration, RBAC or secret finding in the cluster built from main. A digest, not a page: nothing is down.

**Check first:** the failed run's log (the workflow's page on GitHub): one line per image, `FAIL` with each finding's package, installed and fixed versions, and the cluster's findings below.

**Do:** for our own image, update the dependency and let the next build of main deploy it; nothing on our own images is ever accepted. For a vendor's, take its release with the fix (in an update round). If no release has it yet, add one entry per finding to `trivyignore.yaml`: the finding's id and the binary it's in (`paths`), the vendor's tracking issue or why it can't affect us, and an expiry no more than 60 days away (the deploy check refuses one further). An expired entry is looked at again, not extended without a reason.

## Nightly scan red for a week

**Means:** every nightly scan for seven days found something it doesn't accept (`NightlyScanRedForAWeek`, a page). `NightlyScanFailing` is a daily digest and `ImageFindingOld` ages only the findings on main's own images, so a vendor's finding, or several, can otherwise stand for weeks with nothing past the digest.

**Check first:** the latest failed `scan` run: which images are `FAIL`, and for each whether it is ours or a vendor's, and whether its fix is a release we can take (an update round that takes it) or a rebuild we have to make.

**Do:** the same as "Nightly scan failing", and do it this week: take the releases, rebuild our own images on a newer base, and for a vendor with no release yet add scoped, expiring entries to `trivyignore.yaml` (never for our own). The alert clears the first night the scan is green.

## Nightly scan missing

**Means:** no nightly scan has reported a result for 30 hours: the workflow didn't run (Actions disabled, a scheduling outage) or ran but couldn't send its result to Grafana Cloud (its `GRAFANA_CLOUD_OTLP_*` secrets).

**Check first:** the `scan` workflow's recent runs on GitHub, and their "Report" step.

**Do:** run it by hand (`gh workflow run scan.yml`); fix whatever stopped it. Until it reports, nobody is told about a new vulnerability.

## Image build failing

**Means:** main's last build of one of our images (`image-control-plane`, `image-web` or `image-scanner`; `.github/workflows/images.yml`) failed. On main every fixable CRITICAL or HIGH vulnerability, and any secret, fails the build (ADR 0048), so nothing new is published or deployed until it's fixed. A digest, not a page; it pages as *Image finding old* once a finding has stood a week.

**Check first:** the failed run's "Gate" step: each `FAIL` line names the finding, its package and the fixed version. A build that failed before the scan (the Dockerfile, the base image) shows in the step that's red.

**Do:** fix it on our side: a newer base or dependency with the fix, or, when we don't use the package at all, a base without it (the control plane's runs on distroless's base without OpenSSL for that reason: measured with `readelf` and `LD_DEBUG`, it never loaded cc's zlib). Never an ignore entry: nothing on our own images is accepted. Once main's next build is green, it deploys to staging as usual.

## Image finding old

**Means:** a fixable CRITICAL or HIGH finding has been on main's images (the digests staging pins) for at least a week of nightly scans (`scripts/images/scan-deployed.sh` keeps each finding's first night). The ticket (*Image build failing*, *Nightly scan failing*) wasn't enough. This pages.

**Check first:** the latest `scan` run's log ("main's oldest finding has stood …") and its findings, and the open ticket.

**Do:** as *Image build failing*: fix it today, or say in the ticket why it can't be yet and when it will be. If the fix is waiting on a vendor (a base image not rebuilt yet), measure whether we use the package and drop it if we don't.

## Long suite failing

**Means:** a long suite's last run on main or on its schedule failed (ADR 0050). They're too slow to be required checks, so a red one stops nothing: `SweepSuiteFailing` (`sweep.yml`: something on a page is broken; the run's summary names each problem and the pages it shows on, web/README.md "The sweep"), `ConsoleScreensSuiteFailing` (`budgets.yml`: a console screen over its paint or change budget on the seeded data; the figures are in the `console-budgets` artifact), `HostileSuiteFailing` (`hostile.yml`: the job sandbox's 16 attacks), `FailoverSuiteFailing` (`failover.yml`), `K8sSuiteFailing` (`k8s.yml`), `GitopsSuiteFailing` (`gitops.yml`: canaries and rollback), `SecuritySuiteFailing` (`security.yml`: the attacks on the cluster), `E2eSuiteFailing` (`e2e.yml`), `WebBrowserSuiteFailing` (`web.yml`'s browser job), `ApiFuzzSuiteFailing` and `ZapBaselineSuiteFailing` (`api-scans.yml`: a request that made the API answer 5xx, or a Medium alert on a site; the reports are the run's artifacts, `scripts/security/scans.sh` runs the same locally), `RacesSuiteFailing` (`races.yml`: fifty of one money request at once; a red one is a hole in a lock or an idempotency key until shown otherwise, so read the failing test's assertion before anything else).

**Check first:** the failed run on the workflow's page on GitHub, and whether main moved since. Read the hostile and security suites first: a red one may mean a sandbox or cluster rule stopped holding. Until it's read, what that suite proves is unproven.

**Do:** fix the cause on a branch; a flake is a bug in the test, so fix that too rather than rerunning. It clears when the next run passes (`gh workflow run <workflow>.yml` to run one now).

## Long suite missing

**Means:** a long suite hasn't reported a result inside its interval plus a margin. The nightly ones (30 hours: `FailoverSuiteMissing`, `K8sSuiteMissing`, `GitopsSuiteMissing`, `SecuritySuiteMissing`, `E2eSuiteMissing`, `WebBrowserSuiteMissing`) run every night (ADR 0044); the weekly ones (8 days: `HostileSuiteMissing`, `ConsoleScreensSuiteMissing`, `LoadSuiteMissing`) once a week. The workflow didn't run (Actions disabled, a billing stop, a scheduling outage), kept being cancelled or running out of time, or couldn't send its result (its `GRAFANA_CLOUD_OTLP_*` secrets).

**Check first:** the workflow's recent runs on GitHub, and their "Report" step.

**Do:** run it by hand and fix whatever stopped it. Until it reports, nobody hears if that suite goes red.

## Presence unavailable

**Means:** the control plane can't read hosts' presence from Valkey (ADR 0011): more than 5 lookups a minute have failed for 2 minutes (`agents_presence_unavailable_total`). Presence is then unknown, not offline. A booking made now waits in REQUESTED, shown as "Finding your GPU", and is tried again after 1, 2, 4 and 8 s; after that the re-match loop keeps trying it for `scheduling.rematch-wait` (10 minutes). Nothing new starts until Valkey answers, and pages show hosts' status as "Status unknown, checking…" meanwhile (never "offline", which would tell a host their laptop had dropped); the admin dashboard's hosts online shows Unknown. Running sessions go on: leases and heartbeats don't depend on reading presence.

**Check first:** Valkey itself: the `valkey` pod's state and memory (`kubectl -n idleo get pod idleo-valkey-0`, `kubectl -n idleo top pod idleo-valkey-0`), and the control plane's log for `RedisCommandTimeoutException` or connection errors. A restart of Valkey empties presence; agents fill it again within a heartbeat (5 s).

**Do:** bring Valkey back (restart its pod; give it more memory if it was killed for running out). Waiting bookings are matched by themselves once lookups succeed. If it lasted beyond the re-match wait, renters whose bookings ended were told no GPU was free and can book again.

## Retention stopped

**Means:** one retention rule (the alert's `rule`) hasn't run on any instance for a day and a half. Each runs once a day and deletes what the personal data map (docs/reference/personal-data-map.md) says is kept only for a while: uploads, checkpoints, outputs, logs, exports, the security log and the rest. Nothing is lost while it's stopped; things are kept longer than we promise.

**Check first:** Loki, `{service_name="control-plane"} |= "Retention rule"`: a failing rule logs `Retention rule <name> failed` with the error each day. `retention_failures_total` by rule counts them. If there's no line at all, no instance has been up for long enough, or scheduling is off.

**Do:** fix what the error says (most often storage unreachable, docs/runbooks/object-storage.md, or a database timeout on a large first run). The rule catches up by itself at its next run, or restart one instance to run every rule two minutes after it starts.

## Privacy request due

**Means:** a ticket on the topic "A privacy request" or "A grievance" isn't resolved, and its due date is within 7 days or has passed. The due date is `legal.support.response-due` (15 days, LEGAL(confirm)) after it arrived, and can't be set longer: India's IT Rules give a grievance 15 days.

**Check first:** the admin console's Tickets, which lists open tickets by due date, overdue first, highlighted. `support_tickets_overdue` says how many are past due.

**Do:** answer it. A request to see or download one's data: the ticket's "Start an export" (the person gets it by email). A request to delete: tell them Account, Your data, Delete my account, or what stops it (the ticket shows where their deletion stands); never skip the wait unless a legal order says so. A correction we can't make in the app (an email address): make it, and say so. A nomination (section 14 of the DPDP Act: someone to use the person's rights if they die or can't), sent from the account's own email: add a pinned note on the person's record, "Nominee: <name>, <email>, from ticket #<number>", replace it when they change it and delete it when they withdraw it; a request from a nominee is met only against that note and proof of the death or incapacity, LEGAL(confirm). Then resolve the ticket with the answer.

## Image check backlog

**Means:** a renter's own image (ADR 0042) has waited more than 30 minutes for its check. Renters see "Checking your image" and can't book it until the check completes: a check that doesn't finish is never a pass. The scanner (scanner/, its own container) is down, stuck on one check, out of disk, or behind a burst of submissions.

**Check first:** `docker ps` and `docker logs scanner` on the server: is it running, and what does its last "a check ended" line say? `images_checks_waiting` and `images_checks_ended_total` by `outcome` on the Marketplace dashboard: many waiting and none ending is a scanner that isn't working; a few ending slowly is a busy one. `df -h` on the scanner's scratch volume (it refuses a check it hasn't room for, and says so).

**Do:**
- Scanner down or stuck: `docker restart scanner`. Its claims lapse after `images.claim-lasts` and the checks are claimed again; after `images.check-attempts` tries a check ends as not checked, and the renter is told to check it again.
- Out of disk: a check's folder is deleted when it ends, so a full disk is another process's or a check still running; delete what isn't the scanner's.
- Just behind: let it catch up, or run a second scanner (each claims its own checks); the server's room is in ADR 0042.

## Abuse stops

**Means:** more than 3 sessions in an hour, across the fleet, were stopped by their host's runner for running software no renter may run on a host's GPU (ADR 0038): a build on the blocklist by its hash, or a second look-up of a mining pool's domain. Each one suspended its renter's account until an admin has looked at it. Many at once means an attack (someone with several accounts), or a bad entry on the blocklist stopping honest renters.

**Check first:** the admin console's Abuse, open items, newest first. Which signals? One kind from many different renters and many different hosts points at an entry in `agent/distro/blocklist.json` (or a learned build) (a domain that is not only a pool's, say). The same renter again and again, or one host's sessions only, points at a person or a machine. `trust_abuse_stops_total` by `kind` is on the Marketplace dashboard.

**Do:**
- A bad entry: clear every item it stopped (that reinstates the account and refunds the session), then take the entry out and ship a new distribution (docs/runbooks/abuse.md, "Changing the blocklist"). Until the runner updates, the same stops go on happening on laptops that haven't.
- An attack: confirm the items, ban the accounts (a ban is lifted only by clearing its item), and look at the host if every stop was on one machine.
- Say what happened to anyone who wrote in: docs/runbooks/abuse.md has the words for a renter and for a host.

## Payment mismatch

**Means:** the payment reconciliation (ADR 0039) found Razorpay and our ledger disagreeing about a payment or a refund, and nobody has closed the item. It runs every night at 03:15 India time for the day before, and when an admin presses Run in the console. Kinds: a payment or refund Razorpay has and we don't (`missing_ours`), one we have and Razorpay doesn't (`missing_theirs`), a different amount (`amount`), a different state (`status`), a captured payment no top-up was credited for (`captured_not_credited`; the reconciliation has credited it already if the payment checks out), and a payment authorised but not captured (`authorized_not_captured`; never credited).

**Check first:** the admin console's Money, Reconciliation: each open item with both sides' amounts and states and Razorpay's id. `billing_payments_reconciliation_open` is the count. Then Razorpay's dashboard for that id.

**Do:** docs/runbooks/payments.md, "Reconciliation", says what each kind needs. Once put right, the next run marks it fixed by itself; an item that needs nothing (an authorised payment Razorpay will refund by itself) is accepted with a reason.

## Ledger unbalanced

**Means:** the ledger's checks (ADR 0055) found a transaction whose debits aren't its credits, or the whole ledger out of balance. The database refuses such a transaction at commit (V6's constraint trigger), so this means something got past it: a restore from a damaged backup, or an entry written by hand.

**Check first:** the admin console's Ledger, Checks: the latest run, and the trial balance at now. `select * from billing.ledger_check_findings() where check_number in (1, 2)` names each transaction and its net, in paise.

**Do:** stop paying out (hold the batch, docs/runbooks/payouts.md) until it's understood. Find what wrote the transaction from its `ref_type` and `ref_id`. A correction is an adjustment that brings it back to balance, approved by a second admin, never an edit: the ledger refuses one. If it came with a restore, follow docs/runbooks/backups.md and don't reopen on that database.

## Ledger checks failing

**Means:** one or more of the ledger's checks (ADR 0055; the same list as ops/backup/verify-ledger.sh) found something in the last run: a wallet that disagrees with its entries, a hold with the wrong changes, a lot that doesn't add up, a top-up credited twice, a payout without its ledger, a session charged past its cap, or a minute billed without both witnesses.

**Check first:** the admin console's Ledger, Checks: each check's count, and each wallet, hold or lot that disagrees. `select * from billing.ledger_check_findings()` lists every finding with what it's about and the two figures.

**Do:** each check names the flow it guards: docs/runbooks/payments.md for top-ups and refunds, docs/runbooks/payouts.md for payouts, ADR 0017 for metering. Put the cause right, then correct the money with an adjustment (docs/runbooks/month-close.md, "A correction"), and run the checks again from the console.

## Ledger checks silent

**Means:** no run of the ledger's checks has finished for 30 hours, though one has since the instance started: the nightly run (`billing.reconciliation.cron`) isn't running or isn't finishing.

**Check first:** the control plane's log for "Wallet reconciliation", and whether the advisory lock is held (`select * from pg_locks where locktype = 'advisory'`).

**Do:** run them from the console's Ledger, Checks, with a reason. If that run doesn't finish either, the log says why.

## Period reopened

**Means:** the Owner reopened a closed month, with a second admin's approval (ADR 0055). Entries can be dated in it again until it's closed once more.

**Check first:** the admin console's Ledger, Months: who reopened it, when and why. The audit log has `period.reopen`.

**Do:** if nobody expected it, ask the Owner. Tell the CA that a month they had is open again, and send the corrected pack once it's closed again (docs/runbooks/reopening-a-period.md).

## Metering turns failing

**Means:** for 15 minutes, a session's metering turn has kept failing (`metering.turns{outcome="failed"}`). Its minutes aren't decided or charged and its host isn't paid; if it's running, it isn't stopped when its credit runs out (its lease still ends by what's reserved). Other sessions are metered as usual.

**Check first:** Loki, `{service_name="control-plane"} |= "couldn't be metered"`: each line names the session and carries the error. The console's session page shows its state; `select * from metering.metered_sessions where session_id = '<id>'` shows where its settling stopped.

**Do:** fix the cause the error names; the next turn carries on from where it stopped, and nothing is charged twice (each settlement has its own transaction id). If the session's own figures are wrong, don't edit the ledger: correct the money with an approved adjustment (docs/runbooks/month-close.md, "A correction").

## Settlement items stale

**Means:** items of Razorpay's or Stripe's settlements (ADR 0055, ADR 0066) have disagreed with the ledger for more than 3 days without anyone resolving them: a payment or refund we have no record of (`missing_ours`), a payment of ours no settlement carried (`missing_theirs`), a different amount (`amount`), or a fee above the rate we expect (`unexpected_fee`).

**Check first:** the admin console's Settlements: each open item with the provider's figures and ours. They're in the Inbox too, as `settlement`.

**Do:** docs/runbooks/settlement-mismatch.md says what each kind needs and how to resolve it: an approved adjustment that names the item, or a known difference with a reason.

## Usage partitions running out

**Means:** fewer than 2 months past this one have a partition of `metering.usage_minutes` (ADR 0065: one a month, no catch-all). The daily job, `UsagePartitions`, keeps 3 ahead, so it has failed for a month or more. When the months run out, no session's minute can be recorded, and none billed.

**Check first:** Loki, `{service_name="control-plane"} |= "Couldn't create usage partitions ahead"`: the error. On the primary: `select c.relname from pg_inherits i join pg_class c on c.oid = i.inhrelid where i.inhparent = 'metering.usage_minutes'::regclass order by 1 desc limit 5;`

**Do:** fix the cause the log names (usually the function `metering.ensure_usage_partition` refused, or the job's lock was never free). Then make the months by hand through the same function, as the application's user or the migration user: `select metering.ensure_usage_partition(date_trunc('month', now() + interval '<n> month')::date);` for n from 0 to 3. The gauge reads again at the next daily run or start.

## Refund stuck

**Means:** a part of a refund still isn't with the payment provider an hour after it was made (`billing_refunds_stuck`). It's sent again with the same idempotency key, so nothing can be refunded twice.

**Check first:** the control plane's log for `CreditRefunds`, and the part:

```sql
select id, refund_id, payment_id, amount_paise, created_at from billing.refund_parts
where status = 'sending' and created_at < now() - interval '1 hour';
```

**Do:** the provider refusing (an empty balance, a payment too old to refund): fix it in the provider's dashboard and the next try goes. Don't refund by hand there: the part would then be refunded twice over in our books.

## Webhook signatures failing

**Means:** more than 5 Razorpay webhooks, or Checkout answers, in 15 minutes carried a signature that isn't Razorpay's under our secret. Nothing was credited for them: a payment is credited only when its signature checks out, or when we fetched it from Razorpay ourselves.

**Check first:** `billing_payments_signature_failures_total` by `source` (`webhook` or `checkout`). Webhooks only, all at once: the webhook secret was changed in Razorpay's dashboard and not in `RAZORPAY_WEBHOOK_SECRET`, or the other way round. A trickle from many places: someone sending forged ones.

**Do:** a rotation: docs/runbooks/payments.md, "Rotating the webhook secret" (the previous secret is accepted until the time you set). Forged ones: nothing is at risk; note the source addresses from the load balancer's log. Payments still arrive by Checkout and the reconciliation in the meantime.

## Payments failing

**Means:** more than 30% of the payments in the last hour failed, once at least 10 were tried. Failures are counted by method.

**Check first:** `billing_topups_failed_total` by `method`. One method only (UPI, say) points at Razorpay or the banks: Razorpay's status page. Every method: our side, the Checkout script not loading (the Credit page's policy) or orders refused (`payments-unavailable` in the API's errors).

**Do:** Razorpay's side: wait, and tell renters on the status page. Ours: docs/runbooks/payments.md, "Payments failing".

## Chargeback opened

**Means:** a renter's bank disputed one of our payments (Razorpay's `payment.dispute.created`). The renter's bought credit, up to the disputed amount, is frozen until it ends. Evidence must reach Razorpay by the date the dispute gives, or it's lost.

**Check first:** the admin console's Money, Chargebacks: the dispute, its due date, the payment, and the sessions its credit paid for, each with its metering and log.

**Do:** docs/runbooks/payments.md, "Chargebacks": evidence is submitted in Razorpay's dashboard, never from here. Lost, the account is suspended pending review.

## Payout mismatch

**Means:** the payout reconciliation (ADR 0040) found RazorpayX and our payouts disagreeing, and nobody has closed the item. It runs every night at 03:45 India time for the day before, and when an admin presses Run in the console. Kinds: a payout RazorpayX made that isn't ours (`missing_ours`: someone paid from RazorpayX's dashboard), one we sent that RazorpayX doesn't have (`missing_theirs`), a different amount (`amount`), and one that ended differently (`status`). A payout ours was only behind on (a lost webhook) is moved on by the reconciliation itself and isn't an item.

**Check first:** the admin console's Payouts, Reconciliation: each open item with both sides' amounts and statuses and RazorpayX's id. `payouts_reconciliation_open` is the count. Then RazorpayX's dashboard for that payout.

**Do:** docs/runbooks/payouts.md, "Reconciliation", says what each kind needs. Never fix a payout by hand in the database: the ledger posting is what the money check reads. Once put right, the next run marks it fixed; an item that needs nothing (a test payout made from the dashboard) is accepted with a reason.

## Payout stuck

**Means:** a payout has been neither paid nor returned for three days. Its money sits in flight, its host has no other payout while it does, and no webhook or status poll has moved it.

**Check first:** the console's Payouts filtered to created, queued, pending and processing, oldest first. `created` with a last error: RazorpayX never took it (out of reach, or keys). `queued`: the RazorpayX balance was short (see "Payout balance low"). `processing`: RazorpayX or the bank is still holding it; its dashboard says why.

**Do:** docs/runbooks/payouts.md, "A payout that stays unknown". Never give the money back by hand while RazorpayX still has the payout: it may yet be paid, and the host would be paid twice.

## Payouts failing

**Means:** more than 20% of the payouts that ended in the last 6 hours failed, were rejected or cancelled, once at least 5 ended. Each failed payout's money is already back in its host's earnings, and the next run tries again; nobody has lost money, but hosts are waiting.

**Check first:** `payouts_status_total` by `status`, and the console's Payouts filtered to failed: RazorpayX's reason on each (`status_reason`, from its status details). One reason everywhere (`imps_not_allowed`, a bank down) points at RazorpayX or the banks; `insufficient` or account errors point at our RazorpayX account.

**Do:** docs/runbooks/payouts.md, "When payouts fail". Pay one host again from the console (Retry) once the cause is fixed; the rest are paid by the next run.

## Payout balance low

**Means:** the day before payday, RazorpayX's available balance was less than the next run will pay. Payouts would queue at RazorpayX (`queue_if_low_balance`) until the account is funded, and hosts would wait.

**Check first:** the console's Payouts, the balance line: what's due, what's there, and when it was checked. RazorpayX's dashboard for the balance itself.

**Do:** fund the RazorpayX account from the company's current account before 10:00 India time on Monday (docs/runbooks/payouts.md, "Funding payouts"). The alert clears at the next check that finds enough, or once payday has passed.

## Payout reversed

**Means:** a host's bank sent a payout back after it left (`payout.reversed`). The money is in their earnings again, their UPI ID is marked suspect, and no payout goes to it until they check a UPI ID again; they were emailed.

**Check first:** the console's Payouts filtered to reversed: the host, RazorpayX's reason. Several at once on one bank points at the bank, not the hosts.

**Do:** nothing for one: the host checks their UPI ID and the next run pays them. Several: docs/runbooks/payouts.md, "Reversals".

## Audit chain broken

**Means:** a check of the admin audit log's hash chain found a row that doesn't add up: someone may have changed the record of what admins did.

**Do:** docs/runbooks/audit-chain.md. Change nothing in the database.

## Audit chain unchecked

**Means:** the daily check of the audit log's chain hasn't run for 26 hours.

**Do:** docs/runbooks/audit-chain.md, "When the check hasn't run".

## Audit copy missing

**Means:** the newest day with an off-site copy of the audit log ended more than 26 hours ago.

**Do:** docs/runbooks/audit-chain.md, "When a day has no copy".

## Admin reveal burst

**Means:** one admin read more than 20 people's values whole in an hour. Ticket level.

**Do:** read the access log on the Audit log screen, newest first, and ask them why. If there's no good reason, end their sessions (Your access, Everyone's sessions) and follow breach.md.

## Admin personal data export

**Means:** an admin exported personal data: a TDS file, an audit CSV, or a person's export. Ticket level.

**Do:** find it in the audit log (`tds.export`, `tax.export`, `tax.ca_pack`, `list.export`, `export.start`) and check its reason and, where it had one, its approval.

## Admin action at night

**Means:** an audited admin action between 00:00 and 06:00 in that admin's own time zone (their account's). Ticket level.

**Do:** read the audit log for that hour. Someone on call fixing an incident is normal; say so in the ticket. Otherwise ask them.

## Admin new place

**Means:** an admin signed in from a browser or an address they hadn't used. They were emailed too. Ticket level.

**Do:** ask them if it was them. If not, end the session and follow docs/runbooks/admin.md, "A lost passkey".

## Approval in solo mode

**Means:** a gated action has no one else to approve it, so it will run after its delay unless cancelled. Ticket level.

**Do:** read it on the Approvals screen, and cancel it if it's wrong. A second admin holding that permission switches solo mode off by themselves.

## Queue target breached

**Means:** open work of the kind in the alert's `type` has passed its target (the console's Inbox, Targets; ADR 0053). Some targets are legal: a grievance's and a data request's.

**Check first:** Inbox, Breaching soon, by that kind. Who's on each?

**Do:** claim the oldest and decide it on its own screen. If the kind is flooded, assign work across admins, or set a lower priority on what can wait, with a reason. A target that's plainly wrong is the Owner's to change, never one a law sets.

## Chargeback evidence due

**Means:** a chargeback not settled is within 48 hours of Razorpay's evidence deadline, or past it.

**Do:** follow [a breaching chargeback](breaching-chargeback.md). The date is Razorpay's and doesn't move.

## Queue sync stopped

**Means:** the inbox's pass hasn't finished for 15 minutes, so new work isn't arriving, and timers and these alerts have stopped with it. The decisions on each kind's own screen still work.

**Check first:** the control plane's log for `couldn't be read`, and `queues_sync_failures_total` by `type`: one module failing keeps its own items as they were, and the rest carry on. Both instances down shows on the platform alerts first.

**Do:** fix what the log names. Once a pass finishes, every timer is right again: they're worked out from what each module holds, so nothing is lost.

## Admin access granted

**Means:** someone was made an admin (`grant-admin`) or given another admin role. Pages, because it should never be a
surprise.

**Do:** find the `admin.grant` or `admin.role_grant` row in the audit log and confirm it with the person who did it. If
nobody can, revoke it (`revoke-admin`), end every admin session, and follow docs/runbooks/breach.md, "The first hour".

## Admin code failures

**Means:** more than five wrong admin codes or passkeys in 15 minutes across all admins. Five in a row locks that admin
already; this is someone guessing, or one admin with a broken authenticator.

**Do:** read the security log's `admin_code_failed` rows (who and from which address). If it isn't an admin you can
reach and confirm, end that admin's sessions and lock their access until they're granted again.

## Sign in failures burst

**Means:** more than 200 tokens or API keys that don't verify in 10 minutes. Digest level.

**Do:** read the security log's `sign_in_failed` rows by address. One address: block it at Cloudflare. Many: look for a
leaked key list and revoke the keys named in it.

## Phone codes cap reached

**Means:** the day's SMS sign-in codes (`limits.phone-codes-per-day`, 200 by default; ADR 0068) are used up. Until
midnight UTC, asking for a code answers `phone-codes-paused` and the sign-in screen says to use Google or email; nobody
already signed in is affected, and no text is sent, so no more is spent.

**Do:** look at `identity.phone_code_requests` for the day by `country` and by hour (the numbers, devices and addresses
are kept only as hashes). Steady growth across many numbers: raise `LIMITS_PHONECODESPERDAY` (`limits.phone-codes-per-day`) in the
environment's settings and check the budget alert in Google Cloud billing still fits. A burst from few devices or
addresses, or to number ranges in a row: that's SMS pumping. Leave the cap, check Identity Platform's SMS region policy
still lists only open countries and that reCAPTCHA SMS defense is on ENFORCE (docs/runbooks/identity-provider-setup.md),
and block the addresses at Cloudflare.

## Email codes cap reached

**Means:** the day's sign-in codes by email (`limits.email-codes-per-day`, 60 by default; ADR 0084) are used up. Until
midnight UTC, asking for one answers `email-codes-paused` and the sign-in screen says to use a password or Google. Nobody signed
in is affected, but someone new without a Google account can't sign up.

**Do:** look at `identity.email_codes` for the day by hour, and by `email_hash`, `device_hash` and `address_hash` (each is only a
hash). Many different ones, spread over the day: that's growth. Resend's free plan sends 100 emails a day, notices included, so
move to its paid plan first, then raise `LIMITS_EMAILCODESPERDAY` in the environment's settings. A burst from few devices or
addresses: leave the ceiling and block the addresses at Cloudflare.

## Email codes running low

**Means:** four fifths of the day's sign-in codes by email are sent. Digest level.

**Do:** the same look as above, before it reaches the ceiling. Several days in a row is the time to move to Resend's paid plan.

## API probing

**Means:** more than 1,000 answers of 401, 403 or 404 in 10 minutes. Someone is walking the API's paths or ids. Digest
level; the access rules hold (AccessMatrixTests), this is to know.

**Do:** find the address in the ingress's access log; block it at Cloudflare if it keeps on.

## Host certificate flapping

**Means:** more than 20 agent streams replaced by a newer one in 15 minutes. A laptop reconnecting after a network blip
replaces its own stream once; many in a row is one host's certificate used on two machines, or a crashing agent.

**Do:** find the host in the control plane's log ("Replaced by a newer connection"). If it isn't one crashing agent, revoke
the host's certificates from the console's Hosts screen (docs/runbooks/hosts.md) and ask its owner to link it again.
