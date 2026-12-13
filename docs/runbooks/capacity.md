# Capacity

When the service is slow under load, or before it is. What it carries is in [the reference](../reference/capacity.md), and why it's built this way in ADR 0065.

## Is it load?

1. The Platform health dashboard: request latency, the database's connections in use and waiting (`hikaricp_connections_pending`), each control plane's CPU and memory, the database's CPU.
2. Agents: `agents_connected`, and `agents_connect_waiting`. Waiting for more than a minute means the fleet is coming back after an outage. It clears by itself: three control planes took 120 hosts a second with none refused.
3. The statements that cost the most:

   ```
   kubectl -n idleo exec <the primary> -c postgres -- psql -U postgres -d controlplane -c \
     "select calls, round(mean_exec_time::numeric, 1) ms, round(total_exec_time / 1000) s, left(query, 160)
      from pg_stat_statements order by total_exec_time desc limit 20"
   ```

   One statement far above the rest is a missing index, not load: `EXPLAIN (ANALYZE, BUFFERS)` it.

## What to add, and when

| What you see | What to do |
| --- | --- |
| Control planes above 70% of their CPU request for 10 minutes | Raise `controlPlane.autoscaling.maxReplicas`. Each control plane needs 1.5 GB of memory free on a node |
| A control plane above 85% of its memory limit | Add a replica: streams spread over them as agents reconnect |
| Connections waiting (`hikaricp_connections_pending` above 0 for minutes) while the database's CPU is low | A slow statement or a slow outside service is holding them. Find it first: more connections only hide it |
| The database above 60% of its CPU | A larger database: raise `database.resources`, with `shared_buffers` at a quarter of its memory. A changed setting moves the primary to the standby once, a pause of seconds |
| The database reads much from disk (`blks_read` climbing) | More memory for it, the same way |

Change the values in `deploy/apps/idleo/` and push: nobody deploys by hand (ADR 0064).

## Measure a change

On a machine with at least 12 GB for Docker:

```
scripts/k8s/up.sh --load          the cluster, in production's shape
scripts/load/run.sh               the targets; --scale 2 for twice them, --scale 0.3 for a smaller machine
scripts/load/run.sh --keep-data   again, without the 20 minutes of making a year's data
```

To compare two releases, `scripts/load/compare.sh <commit>` does it for you: this tree, then that commit's server on the same data, then this tree again, and it says which figures got worse in both of this tree's runs (ADR 0071). A red weekly `load` run is that, against main a week before: open its summary, find the figure, and read the commits of that week that touch its path (the slowest routes and `statements.txt` of each run are in the artifact).

To compare two settings, use one machine and one set of data, and measure the first again at the end: machines differ too much to compare two runs on different ones. For the pooler, `LOAD_POOLER=off scripts/k8s/up.sh --load`, then `on`, then `off`, with `run.sh` after each (`--keep-data` after the first).

It prints each budget, the slowest routes and what each pod used, and keeps everything in `private/load/<time>/`, the most expensive statements too.
