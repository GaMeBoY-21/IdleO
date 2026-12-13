#!/usr/bin/env bash
# A release against another on one machine (docs/reference/capacity.md, "Against itself"): the weekly load test. Runners
# differ in speed by up to two, so a figure from one says little against a budget; against another release on the same
# runner, the same data and the same load, it says whether a change made the service slower.
#
#   scripts/load/compare.sh BASELINE [run.sh's options]    e.g. compare.sh "$(git rev-list -1 --before='7 days ago' HEAD)"
#
# Three measurements in a row, each with this tree's load (run.sh, api.js and the swarm: one instrument for both): this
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

# One measurement: whose server, then its run's name. The first seeds the database; the others take it as it is.
data=()
measure() {
  local server="$1" name="$2"
  shift 2
  log "$name: $([[ -n "$server" ]] && echo "the baseline's server, ${baseline:0:12}" || echo "this tree's server, $(git rev-parse --short=12 HEAD)")"
  LOAD_SERVER="$server" scripts/k8s/up.sh --load || fail "the cluster couldn't take $name's server"
  LOAD_BUDGETS=off LOAD_RUN_NAME="$name" scripts/load/run.sh ${data[@]+"${data[@]}"} "$@" ||
    fail "$name's measurement failed (above)"
  data=(--keep-data)
}
measure "" candidate-1 "$@"
measure "$tree" baseline "$@"
measure "" candidate-2 "$@"

newest() { find "$state" -maxdepth 1 -type d -name "2*-$1" | sort | tail -n 1; }
log "this tree against ${baseline:0:12}"
python3 scripts/load/report.py --compare "$(newest candidate-1)" "$(newest baseline)" "$(newest candidate-2)" |
  tee "$(newest candidate-2)/comparison.txt"
