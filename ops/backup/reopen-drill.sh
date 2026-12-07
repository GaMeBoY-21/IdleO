#!/usr/bin/env bash
# Proves the service reopens on its backups after the whole database is lost (docs/runbooks/backups.md "Reopening on the
# backups"), on the Mac's cluster made by plain Helm (scripts/k8s/up.sh), whose database it deletes: a person is given credit,
# a base backup is taken and more credit given after it, the WAL is archived; then the control planes stop and the Cluster and
# its disks go. reopen.sh makes it again, the control planes start, and the person must have every paisa, signed in through
# the API; the new database must archive under its new name. It prints how long the service was gone.
set -euo pipefail
log() { printf 'reopen drill: %s\n' "$*"; }
fail() { printf 'reopen drill: FAIL: %s\n' "$*" >&2; exit 1; }
. "$(dirname "$0")/../../scripts/k8s/lib.sh"
cd "$k8s_root"
root="$k8s_root"
cluster_exists || fail "there's no cluster; scripts/k8s/up.sh makes it"
! kubectl get namespace flux-system >/dev/null 2>&1 || fail "this cluster is under Flux, which would put the database back; use scripts/k8s/up.sh"
in_namespace() { kubectl -n "$namespace" "$@"; }
out="$k8s_state/logs" state="$k8s_state/drill" api="$api_url" sign_in="$sign_in_url" grpc_port="$agents_port" operator_name=reopen-drill
mkdir -p "$out" "$state"
# shellcheck source=scripts/lib/stack.sh
. "$root/scripts/lib/stack.sh"
export CURL_CA_BUNDLE="$local_ca/ca.pem"
live() { in_namespace exec -i "$(in_namespace get cluster idleo-database -o jsonpath='{.status.currentPrimary}')" -c postgres -- psql -X -v ON_ERROR_STOP=1 -U postgres -d controlplane -At "$@"; }
grant() {
  OPERATOR=reopen-drill scripts/k8s/ops.sh grant-credits --user "$person" --paise "$1" --reason "'Reopen drill'" --key "$user-$1" \
    >>"$out/reopen-drill.log" 2>&1 || fail "grant-credits failed; see private/k8s/logs/reopen-drill.log"
}
balance() { curl -sf "$api/v1/wallet" -H "Authorization: Bearer $token" | json_get .balancePaise; }
name_now="$(helm get values idleo -n "$namespace" -o json | python3 -c 'import json, sys; print(((json.load(sys.stdin).get("database") or {}).get("backups") or {}).get("name") or "idleo-database")')"

user="reopen-$(date -u +%Y%m%d%H%M%S)"
token="$(stack_token "$user")"
person="$(curl -sf "$api/v1/me" -H "Authorization: Bearer $token" | json_get .id)" || fail "the drill's person couldn't sign in"
grant 5000
in_namespace apply -f - >/dev/null <<YAML
apiVersion: postgresql.cnpg.io/v1
kind: Backup
metadata: { name: $user }
spec:
  cluster: { name: idleo-database }
  method: plugin
  pluginConfiguration: { name: barman-cloud.cloudnative-pg.io }
YAML
in_namespace wait "backup/$user" --for=jsonpath='{.status.phase}'=completed --timeout=10m >/dev/null || fail "the base backup didn't complete"
grant 700
[[ "$(balance)" == 5700 ]] || fail "the person has $(balance) paise, not 5700"
segment="$(live -c 'select pg_walfile_name(pg_switch_wal())')"
deadline=$((SECONDS + 120))
until [[ "$(live -c "select coalesce(last_archived_wal, '') >= '$segment' from pg_stat_archiver")" == t ]]; do
  ((SECONDS < deadline)) || fail "the WAL wasn't archived within 2 minutes"
  sleep 1
done
log "a person has ₹57.00, ₹7.00 of it since the base backup; now the database is lost"

gone=$SECONDS
replicas="$(in_namespace get hpa idleo-control-plane -o jsonpath='{.spec.minReplicas}')"
in_namespace scale deployment/idleo-control-plane --replicas=0 >/dev/null
in_namespace wait pod -l idleo.in/control-plane=true --for=delete --timeout=2m >/dev/null 2>&1 || true
in_namespace delete cluster idleo-database --wait >/dev/null
in_namespace delete pvc -l cnpg.io/cluster=idleo-database --ignore-not-found --wait >/dev/null
as="idleo-database-$(date -u +%Y%m%d%H%M%S)"
ops/backup/reopen.sh --as "$as" | sed 's/^/  /'
tag="$(helm get values idleo -n "$namespace" -o json | python3 -c 'import json, sys; print(json.load(sys.stdin)["images"]["tag"])')"
# What committing the two values to git does under Flux: the release carries them from now on.
helm upgrade idleo deploy/helm/idleo -n "$namespace" --reuse-values --set-string images.tag="$tag" \
  --set database.recovery.from="$name_now" --set database.backups.name="$as" --timeout 15m >>"$out/reopen-drill.log" 2>&1 ||
  fail "the release didn't take the new values; see private/k8s/logs/reopen-drill.log"
in_namespace scale deployment/idleo-control-plane --replicas="$replicas" >/dev/null
in_namespace rollout status deployment/idleo-control-plane --timeout=5m >/dev/null || fail "the control plane didn't come back"
deadline=$((SECONDS + 60))
until [[ "$(balance 2>/dev/null)" == 5700 ]]; do
  ((SECONDS < deadline)) || fail "the person has $(balance || true) paise after reopening, not 5700"
  sleep 1
done
log "reopened after $((SECONDS - gone)) s; the person has their ₹57.00"
deadline=$((SECONDS + 180))
live -c 'select pg_switch_wal()' >/dev/null
until [[ "$(live -c "select last_archived_time is not null and (last_failed_time is null or last_failed_time < last_archived_time) from pg_stat_archiver")" == t ]]; do
  ((SECONDS < deadline)) || fail "the new database isn't archiving its WAL"
  sleep 2
done
log "PASS: and it archives its own backups, under $as"
