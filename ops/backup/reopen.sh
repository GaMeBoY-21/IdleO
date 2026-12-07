#!/usr/bin/env bash
# Makes idleo-database itself from its backups, once the old one is gone (ADR 0047, docs/runbooks/backups.md "Reopening on the
# backups"): both instances and their disks lost, or the data wrong throughout and the old Cluster deleted on purpose. The
# Cluster is the chart's own, with the installed release's values, told to recover; the service then reopens on it.
#
#   ops/backup/reopen.sh --as idleo-database-2                     everything archived
#   ops/backup/reopen.sh --as idleo-database-2 --to 2026-12-07T10:00:00+05:30
#
#   --as NAME     the new name this database's own backups are kept under; never one used before, or it would write over the
#                 backups it came from
#   --from NAME   the name the lost one's are under (default: the installed release's database.backups.name)
#   --namespace   default idleo
#
# It refuses while an idleo-database exists, and while a control plane runs: nothing may write until the checks below have
# passed. Once the database answers it erases the erased list again (ADR 0037) and runs the money check
# (verify-ledger.sh). It starts no control plane: the runbook's last step does, after the same two values are in git
# (database.recovery.from, database.backups.name), so the next release keeps them.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$(pwd)"
export KUBECONFIG="${KUBECONFIG:-$root/private/k8s/kubeconfig}"
fail() { printf 'reopen: %s\n' "$*" >&2; exit "${2:-1}"; }
as="" from="" to="" namespace=idleo
while (($#)); do
  case "$1" in
    --as) as="$2"; shift 2 ;;
    --from) from="$2"; shift 2 ;;
    --to) to="$2"; shift 2 ;;
    --namespace) namespace="$2"; shift 2 ;;
    -h | --help) sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "reopen: unknown option $1 (--help)" >&2; exit 2 ;;
  esac
done
[[ -n "$as" ]] || { echo "reopen: give the new backups a name: --as idleo-database-2" >&2; exit 2; }
in_namespace() { kubectl -n "$namespace" "$@"; }
! in_namespace get cluster idleo-database >/dev/null 2>&1 ||
  fail "idleo-database exists. If its data is really lost, the runbook says how to delete it first; this never does."
running="$(in_namespace get pods -l idleo.in/control-plane=true --field-selector=status.phase=Running -o name)"
[[ -z "$running" ]] || fail "a control plane is running ($running): stop every one first, so nothing writes before the checks"

values="$(mktemp)"
trap 'rm -f "$values"' EXIT
helm get values idleo --namespace "$namespace" -o yaml >"$values"
if [[ -z "$from" ]]; then
  from="$(python3 -c 'import sys, yaml; v = yaml.safe_load(open(sys.argv[1])) or {}
print(((v.get("database") or {}).get("backups") or {}).get("name") or "idleo-database")' "$values")"
fi
echo "reopen: making idleo-database from the backups under $from, up to ${to:-the latest}; its own go under $as"
# Applied as whoever applies the chart here (Helm, or Flux's helm-controller), read from a part of it that's still there: under
# any other name the next release would find these fields someone else's, and stop.
manager="$(in_namespace get networkpolicy idleo-database --show-managed-fields -o jsonpath='{.metadata.managedFields[0].manager}')" ||
  fail "the release isn't installed here: idleo-database's network policy is gone too"
started=$SECONDS
helm template idleo deploy/helm/idleo --namespace "$namespace" -f "$values" --set database.recovery.from="$from" \
  --set-string database.recovery.to="$to" --set database.backups.name="$as" --show-only templates/database.yaml |
  in_namespace apply --server-side --force-conflicts --field-manager="${manager:-helm}" -f - >/dev/null
# The whole Cluster, its standby too: a database that could be lost again at once isn't one to reopen on.
deadline=$((SECONDS + ${REOPEN_TIMEOUT:-3600}))
until [[ "$(in_namespace get cluster idleo-database -o jsonpath='{.status.conditions[?(@.type=="Ready")].status}' 2>/dev/null)" == True ]]; do
  ((SECONDS < deadline)) || fail "not ready in time; kubectl -n $namespace describe cluster idleo-database, and its full-recovery job's log"
  sleep 3
done
echo "reopen: the database is ready, in $((SECONDS - started)) s"
OPERATOR="${OPERATOR:-reopen}" scripts/k8s/ops.sh reapply-erasures >&2 ||
  fail "erasing the erased list again failed; don't reopen until it has run"
ops/backup/verify-ledger.sh --cluster idleo-database || fail "the money check failed; don't reopen, and find out why first"
echo "reopen: ready to serve. Put database.recovery.from=$from and database.backups.name=$as in the environment's values, then start the control plane (docs/runbooks/backups.md)"
