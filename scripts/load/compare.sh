#!/usr/bin/env bash
# A release against another on one machine (docs/reference/capacity.md, "Against itself"): the weekly load test. Runners
# differ in speed by up to two, so a figure from one says little against a budget; against another release on the same
# runner, the same data and the same load, it says whether a change made the service slower.
#
#   scripts/load/compare.sh BASELINE [run.sh's options]    e.g. compare.sh "$(git rev-list -1 --before='7 days ago' HEAD)"
#
# The year's data goes in on BASELINE's server, with its schema and its seed, as production's was written by the release
# before; this tree's server then migrates it, as a release does, and each new migration's time on it is read from Flyway's
# history into migrations.txt. One that ran in a transaction for a second or more held its locks that long, which ADR 0074
# forbids: the comparison fails.
#
# Then three measurements in a row, each with this tree's load (run.sh, api.js and the swarm: one instrument for both): this
# tree's server, then BASELINE's (its control plane and chart, on the same database: an older release on a newer schema,
# as ADR 0046 promises), then this tree's again. report.py --compare then fails on a figure both of this tree's runs make
# more than 15% worse. The cluster is made or upgraded with up.sh --load; everything is kept in private/load/.
set -euo pipefail
log() { printf 'load: %s\n' "$*"; }
fail() { printf 'load: FAIL: %s\n' "$*" >&2; exit 1; }
. "$(dirname "$0")/../k8s/lib.sh"
cd "$k8s_root"
(($# >= 1)) || fail "usage: $0 BASELINE [run.sh's options]"
baseline="$(git rev-parse --verify --quiet "$1^{commit}")" || fail "$1 isn't a commit here (fetch it first)"
shift
state="$k8s_root/private/load"
tree="$state/baseline"
mkdir -p "$state"

# The baseline's server, from a worktree of its own.
git worktree remove --force "$tree" 2>/dev/null || rm -rf "$tree"
git worktree add --quiet --detach "$tree" "$baseline" || fail "the baseline's worktree couldn't be made"
trap 'git worktree remove --force "$tree" 2>/dev/null || true' EXIT

psql_admin() {
  kubectl -n "$namespace" exec -i "$(kubectl -n "$namespace" get cluster idleo-database -o jsonpath='{.status.currentPrimary}')" \
    -c postgres -- psql -U postgres -d controlplane -X -v ON_ERROR_STOP=1 "$@"
}
# A week-old pom may need artifacts this tree's doesn't, which the image build can't wait for Maven Central to give it.
if [[ -n "${IDLEO_MAVEN_REPOSITORY:-}" ]]; then
  log "seed: the baseline's Maven dependencies"
  scripts/lib/maven-repository.sh "$tree/control-plane" || fail "the baseline's Maven dependencies couldn't be fetched"
fi
log "seed: the baseline's server, schema and seed, ${baseline:0:12}"
LOAD_SERVER="$tree" scripts/k8s/up.sh --load || fail "the cluster couldn't take the baseline's server"
LOAD_SEED_SQL="$tree/scripts/load/seed.sql" LOAD_RUN_NAME=seed scripts/load/run.sh --seed-only "$@" ||
  fail "the year's data couldn't go in on the baseline's schema (above)"
seeded="$(psql_admin -tA -c 'select max(installed_rank) from flyway.flyway_schema_history')"

# One measurement: whose server, then its run's name, each on the database as the one before left it.
measure() {
  local server="$1" name="$2"
  shift 2
  log "$name: $([[ -n "$server" ]] && echo "the baseline's server, ${baseline:0:12}" || echo "this tree's server, $(git rev-parse --short=12 HEAD)")"
  LOAD_SERVER="$server" scripts/k8s/up.sh --load || fail "the cluster couldn't take $name's server"
  LOAD_BUDGETS=off LOAD_RUN_NAME="$name" scripts/load/run.sh --keep-data "$@" || fail "$name's measurement failed (above)"
}
measure "" candidate-1 "$@"

newest() { find "$state" -maxdepth 1 -type d -name "2*-$1" | sort | tail -n 1; }
# The week's migrations, as this tree's server ran them on the year's data. One outside a transaction (its .sql.conf says
# so) builds an index concurrently, which writes don't wait for: its time is only reported.
migrations="$(newest candidate-1)/migrations.txt"
{
  echo "The migrations since ${baseline:0:12}, on $(psql_admin -tA -c "select pg_size_pretty(pg_database_size('controlplane'))") of data:"
  psql_admin -tA -F ' ' -c "select version, execution_time from flyway.flyway_schema_history
      where installed_rank > $seeded and success order by installed_rank" |
    while read -r version millis; do
      file="$(find control-plane/src/main/resources/db/migration -name "V${version}__*.sql" | head -n 1)"
      if grep -qs '^executeInTransaction=false' "$file.conf"; then
        how="outside a transaction"
      elif ((millis >= 1000)); then
        how="in a transaction: TOO LONG, its locks held a second or more (ADR 0074)"
      else
        how="in a transaction"
      fi
      printf '  %7d ms  %s, %s\n' "$millis" "$(basename "$file" .sql)" "$how"
    done
} >"$migrations"
grep -q '^  ' "$migrations" || echo "  none" >>"$migrations"
cat "$migrations"

measure "$tree" baseline "$@"
measure "" candidate-2 "$@"

log "this tree against ${baseline:0:12}"
python3 scripts/load/report.py --compare "$(newest candidate-1)" "$(newest baseline)" "$(newest candidate-2)" |
  tee "$(newest candidate-2)/comparison.txt"
cat "$migrations"
! grep -q 'TOO LONG' "$migrations" || fail "a migration held its locks for a second or more on the year's data (above)"
