#!/usr/bin/env bash
# The load test (ADR 0065, docs/runbooks/capacity.md): the Mac's k3d cluster in production's shape (values-load.yaml: three
# control planes, the database and its standby), its database at the launch year's size, then ten thousand agents' streams
# (agent/swarm) and the API's real mix (api.js, k6) at once. It prints what each saw and what each pod used, writes it all to
# private/load/<time>/, and fails if a budget is missed.
#
#   scripts/load/run.sh                  the targets: 10,000 hosts, 300 requests/s, then 1,000 for 5 minutes
#   scripts/load/run.sh --scale 2        twice them; 0.1, a tenth: a quick look that the whole thing works
#   scripts/load/run.sh --keep-data      the database as the last run left it, without seeding it again
#   scripts/load/run.sh --seed-only      seeds the database, then stops (compare.sh: the year's data on the baseline's schema)
#   scripts/load/run.sh --only api|agents
#
# LOAD_BUDGETS=off measures without judging against the budgets (scripts/load/compare.sh judges a release against
# another instead), LOAD_RUN_NAME is added to the run's folder name, and LOAD_SEED_SQL is the seed to use (this tree's
# scripts/load/seed.sql; compare.sh gives the baseline's, for the baseline's schema).
#
# It needs the cluster from `scripts/k8s/up.sh --load`. The agents and k6 run as containers beside the cluster's node, on its
# network and off its CPU accounting, so the pods' figures are only the server's.
set -euo pipefail
log() { printf 'load: %s\n' "$*"; }
fail() { printf 'load: FAIL: %s\n' "$*" >&2; exit 1; }
. "$(dirname "$0")/../k8s/lib.sh"
cd "$k8s_root"

k6_image='ghcr.io/gameboy-21/ci-images:k6-2.1.0@sha256:65c920dc067d5e2e00befbf982af6ad6ad0117034e8b1c65817c7975c52d4669'
rust_image='ghcr.io/gameboy-21/ci-images:rust-1.99-slim-trixie@sha256:f6c4a35d21dbb3c89d7a8d056c193e94fc09037f2b58dd858b09c39a47dd02d7'
debian_image='ghcr.io/gameboy-21/ci-images:debian-trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0'
scale=1 keep_data=false seed_only=false only=both
seed_sql="${LOAD_SEED_SQL:-scripts/load/seed.sql}"
while (($# > 0)); do
  case "$1" in
    --scale) scale="$2"; shift ;;
    --keep-data) keep_data=true ;;
    --seed-only) seed_only=true ;;
    --only) only="$2"; shift ;;
    *) fail "unknown option $1" ;;
  esac
  shift
done
times() { python3 -c "import sys; print(max(1, round(float(sys.argv[1]) * float(sys.argv[2]))))" "$1" "$scale"; }
hosts="$(times 10000)"
steady="$(times 300)"
peak="$(times 1000)"
renters="$(times 6000)"
ledger="${LOAD_LEDGER:-$(times 5000000)}"
minutes="${LOAD_MINUTES:-$(times 3000000)}"
steady_for="${LOAD_STEADY_FOR:-5m}"
peak_for="${LOAD_PEAK_FOR:-5m}"

cluster_exists || fail "there's no cluster; scripts/k8s/up.sh --load makes it"
in_namespace() { kubectl -n "$namespace" "$@"; }
node="k3d-$cluster-server-0"
network="k3d-$cluster"
node_ip="$(docker inspect "$node" --format "{{(index .NetworkSettings.Networks \"$network\").IPAddress}}")"
state="$k8s_root/private/load"
out="$state/$(date +%Y%m%d-%H%M%S)${LOAD_RUN_NAME:+-$LOAD_RUN_NAME}"
mkdir -p "$out" "$state/fleet"
log "$hosts hosts, $steady requests/s for $steady_for then $peak for $peak_for, $renters renters; writing to ${out#"$k8s_root"/}"

primary() { in_namespace get cluster idleo-database -o jsonpath='{.status.currentPrimary}'; }
psql_admin() { in_namespace exec -i "$(primary)" -c postgres -- psql -U postgres -d controlplane -X "$@"; }

# The swarm, built for the node's own architecture, once for each change of the agent's source.
swarm_bin="$state/idleo-swarm"
if [[ "$only" != api ]]; then
  log "building the swarm"
  docker run --rm -v "$k8s_root:/src:ro" -v idleo-load-cargo:/usr/local/cargo/registry -v idleo-load-target:/target \
    -v "$state:/out" -w /src/agent "$rust_image" \
    sh -c 'RUSTUP_TOOLCHAIN= CARGO_TARGET_DIR=/target cargo build --release --locked -p swarm && cp /target/release/idleo-swarm /out/' \
    >"$out/swarm-build.log" 2>&1 || fail "the swarm didn't build; see ${out#"$k8s_root"/}/swarm-build.log"
fi
swarm() { docker run --rm --network "$network" --ulimit nofile=200000:200000 --name "$1" -v "$state:/load" "$debian_image" /load/idleo-swarm "${@:2}"; }

if [[ "$keep_data" == false ]]; then
  # The fleet's certificates, from the CA the cluster's control plane trusts: the local Secret's, development's own.
  log "making $hosts hosts"
  (
    umask 077
    for name in HOSTS_CA_INTERMEDIATE_CERTIFICATE:ca.pem HOSTS_CA_INTERMEDIATE_PRIVATE_KEY:ca.key HOSTS_CA_ROOT_CERTIFICATE:root.pem; do
      in_namespace get secret idleo-control-plane -o "jsonpath={.data.${name%%:*}}" | base64 -d >"$state/fleet/${name##*:}"
    done
  )
  swarm idleo-load-prepare prepare --hosts "$hosts" --ca-cert /load/fleet/ca.pem --ca-key /load/fleet/ca.key --out /load/fleet >"$out/prepare.log" 2>&1 ||
    fail "the hosts couldn't be made; see ${out#"$k8s_root"/}/prepare.log"
  rm -f "$state/fleet/ca.key"
  (umask 077 && openssl rand -hex 24 >"$state/fleet/admin-token")

  log "seeding the database: people, sessions and payments first"
  OPERATOR=load-test scripts/k8s/ops.sh seed-console >"$out/seed.log" 2>&1 || fail "seed-console failed; see ${out#"$k8s_root"/}/seed.log"
  log "then $ledger ledger transactions and $minutes usage minutes"
  # What the notices are now, from the settings the control plane serves with.
  notices() { sed -n "s/^    $1-version: //p" control-plane/src/main/resources/application.yaml; }
  # The seed and the fleet on one standard input: \copy reads what follows it, up to its end mark.
  python3 - "$seed_sql" "$state/fleet/hosts.csv" <<'PY' |
import sys
sql, csv = open(sys.argv[1]).read(), open(sys.argv[2]).read()
copy = "\\copy fleet from pstdin with (format csv)\n"
assert sql.count(copy) == 1
sys.stdout.write(sql.replace(copy, "copy fleet from stdin with (format csv);\n" + csv + "\\.\n"))
PY
    psql_admin -v renters="$renters" -v ledger="$ledger" -v minutes="$minutes" -v issuer="$sign_in_url" \
      -v terms="$(notices terms)" -v privacy="$(notices privacy)" -v admin_token="$(cat "$state/fleet/admin-token")" \
      >>"$out/seed.log" 2>&1 || fail "the seed failed; see ${out#"$k8s_root"/}/seed.log"
fi
# The console's calls need an admin's session, which lasts 8 hours: this run's, whenever the data was made.
psql_admin -c "update identity.admin_sessions set expires_at = now() + interval '8 hours', ends_by = now() + interval '8 hours',
    factor_at = now(), last_used_at = now()
  where token_hash = sha256(convert_to('$(cat "$state/fleet/admin-token")', 'UTF8'))" >/dev/null || fail "the admin's session couldn't be renewed"
log "the database holds $(psql_admin -tA -c "select pg_size_pretty(pg_database_size('controlplane'))")"
[[ "$seed_only" == false ]] || exit 0
psql_admin -c 'create extension if not exists pg_stat_statements' -c 'select pg_stat_statements_reset()' >/dev/null ||
  fail "the database keeps no statement statistics"
# A statement a connection had prepared before the reset is kept with its constants as written, not as $1, and then
# explained as a different statement: from one run to the next it would look new, and be planned another way. So the
# server's connections are dropped here, for its pool to make again and prepare everything afresh.
psql_admin -c 'select pg_terminate_backend(pid) from pg_stat_activity
    where datname = current_database() and usename <> current_user' >/dev/null || fail "the server's connections couldn't be dropped"

# The statements that cost the most so far: kept through the run, so one that ends the database still says what did it.
statements() {
  psql_admin -c "select calls, round(mean_exec_time::numeric, 2) as mean_ms, round(total_exec_time::numeric / 1000, 1) as total_s,
      left(regexp_replace(query, '\s+', ' ', 'g'), 400) as query
    from pg_stat_statements where query not ilike '%role%password%' order by total_exec_time desc limit 40" \
    >"$out/statements.new" 2>/dev/null && mv "$out/statements.new" "$out/statements.txt" || true
}
# What each pod uses, every ten seconds, beside the run.
(
  for ((turn = 1; ; turn++)); do
    printf '%s\n' "$(date +%s)"
    kubectl -n "$namespace" top pods --no-headers 2>/dev/null || true
    # The whole node (Traefik and Kubernetes with it) and the generators, in the same form.
    docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}' 2>/dev/null | python3 -c '
import sys
for line in sys.stdin:
    name, cpu, memory = line.split()[:3]
    unit = {"GiB": 1024, "MiB": 1}.get(memory[-3:])
    if unit and ("server-0" in name or "load" in name):
        print("machine:" + name, f"{float(cpu[:-1]) * 10:.0f}m", f"{float(memory[:-3]) * unit:.0f}Mi")' || true
    ((turn % 3)) || statements
    sleep 10
  done
) >"$out/pods.txt" &
watching=$!
cleanup() {
  kill "$watching" 2>/dev/null || true
  wait "$watching" 2>/dev/null || true
  docker rm -f idleo-load-agents idleo-load-k6 >/dev/null 2>&1 || true
}
trap cleanup EXIT

# Whether the machine itself ran out of memory since the run began, rather than a pod reaching its own limit: the kernel then
# kills whatever it likes, and the run measured the machine, not the service.
kernel() { docker run --rm --privileged --pid=host "$debian_image" "$@"; }
began="$(kernel cut -d. -f1 /proc/uptime)"
machine_ran_out() {
  kernel dmesg | python3 -c '
import re, sys
kills = [line for line in sys.stdin if "global_oom" in line and float(re.match(r"\[\s*([\d.]+)", line).group(1)) >= float(sys.argv[1])]
print(*(re.search(r"task=([^,]+)", line).group(1) for line in kills))
sys.exit(not kills)' "$began"
}

duration() { python3 -c "import sys; print(sum(int(t[:-1]) * (60 if t[-1] == 'm' else 1) for t in sys.argv[1:]))" "$@"; }
run_for="$(duration 90s "$steady_for" "$peak_for")"
agents_pid=""
if [[ "$only" != api ]]; then
  log "opening $hosts streams"
  swarm idleo-load-agents run --server "$node_ip:$agents_port" --ca /load/fleet/root.pem --identities /load/fleet/identities.jsonl \
    --hosts "$hosts" --rate "${LOAD_CONNECT_RATE:-200}" --seconds "$((run_for + 600))" >"$out/agents.jsonl" 2>"$out/agents.log" &
  agents_pid=$!
  deadline=$((SECONDS + 420))
  until connected="$(tail -n 1 "$out/agents.jsonl" | python3 -c 'import json, sys; print(json.loads(sys.stdin.read() or "{}").get("connected", 0))')" &&
    ((connected >= hosts * 99 / 100)); do
    kill -0 "$agents_pid" 2>/dev/null || fail "the swarm stopped; see ${out#"$k8s_root"/}/agents.log"
    ((SECONDS < deadline)) || { log "only $connected of $hosts streams are open after 7 minutes; carrying on with those"; break; }
    sleep 5
  done
  log "$connected streams open"
fi

status=0
budgets_off=()
[[ "${LOAD_BUDGETS:-on}" == on ]] || budgets_off=(--no-thresholds)
if [[ "$only" != agents ]]; then
  log "the API's load, for $((run_for / 60)) minutes"
  (umask 077 && scripts/load/tokens.py "$sign_in_url" "$renters" >"$state/fleet/tokens.json") || fail "the renters couldn't sign in"
  docker run --rm --network "$network" --name idleo-load-k6 --ulimit nofile=100000:100000 --memory 1500m --memory-swap 1500m \
    --add-host "api.idleo.localhost:$node_ip" -v "$state/fleet/tokens.json:/fleet/tokens.json:ro" \
    -v "$k8s_root/scripts/load:/scripts:ro" -v "$out:/out" --user "$(id -u):$(id -g)" \
    -e API_URL="$api_url" -e ADMIN_ORIGIN="$admin_url" -e ADMIN_TOKEN="$(cat "$state/fleet/admin-token")" \
    -e STEADY_RPS="$steady" -e PEAK_RPS="$peak" -e STEADY_FOR="$steady_for" -e PEAK_FOR="$peak_for" \
    "$k6_image" run --quiet ${budgets_off[@]+"${budgets_off[@]}"} --summary-export /out/k6.json /scripts/api.js \
    >"$out/k6.txt" 2>&1 || status=$?
else
  sleep "$run_for"
fi
statements
# How the database runs the statements, costliest first (plans.sql); report.py names a hot one that reads a whole
# growing table.
psql_admin -q <scripts/load/plans.sql >"$out/plans.txt" 2>&1 || log "the plans couldn't be read; see ${out#"$k8s_root"/}/plans.txt"
python3 scripts/load/report.py "$out" | tee "$out/summary.txt"
if killed="$(machine_ran_out)"; then
  fail "this machine ran out of memory and killed $killed, so these numbers say nothing about the service"
fi
# A hot statement reading a whole growing table is an index lost or never made, whatever the times say.
if [[ ${#budgets_off[@]} == 0 ]] && python3 scripts/load/report.py --scans "$out" >/dev/null; then
  fail "a hot statement reads a whole table that grows (above, and ${out#"$k8s_root"/}/plans.txt)"
fi
((status == 0)) || fail "$([[ ${#budgets_off[@]} == 0 ]] && echo "a budget was missed (above)" || echo "k6 failed ($status)"); ${out#"$k8s_root"/} has everything"
if [[ ${#budgets_off[@]} == 0 ]]; then log "every budget was met"; else log "measured, without the budgets"; fi
