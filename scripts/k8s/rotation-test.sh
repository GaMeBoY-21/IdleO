#!/usr/bin/env bash
# Rotating the database's application password, as docs/runbooks/secrets.md says (ADR 0062), on the Mac's cluster (or
# the k8s job's): a new password into the Secret, CloudNativePG changes the role's to match, the new one signs in over
# TLS and the old one is refused, and the control plane restarts and is ready on it. The k8s job runs it after the smoke
# test. The cluster's Secret differs from the committed stand-in afterwards: scripts/k8s/up.sh, or Flux, puts it back.
set -euo pipefail
log() { printf 'rotation: %s\n' "$*"; }
fail() { printf 'rotation: FAIL: %s\n' "$*" >&2; exit 1; }
. "$(dirname "$0")/lib.sh"
cd "$k8s_root"
cluster_exists || fail "there's no cluster; scripts/k8s/up.sh makes it"
in_namespace() { kubectl -n "$namespace" "$@"; }

secret=idleo-database-application
primary="$(in_namespace get pods -l cnpg.io/cluster=idleo-database,cnpg.io/instanceRole=primary -o jsonpath='{.items[0].metadata.name}')"
[[ -n "$primary" ]] || fail "no primary instance of idleo-database"

# Signs in as idleo_app with a password, over TLS, from the primary's pod; prints 1 when it worked.
signs_in() {
  in_namespace exec "$primary" -c postgres -- env PGPASSWORD="$1" PGCONNECT_TIMEOUT=5 \
    psql "host=idleo-database-rw dbname=controlplane user=idleo_app sslmode=require" -tAc 'select 1' 2>/dev/null || true
}

old="$(in_namespace get secret "$secret" -o jsonpath='{.data.password}' | base64 --decode)"
[[ "$(signs_in "$old")" == 1 ]] || fail "idleo_app doesn't sign in with the Secret's password before the rotation"
new="$(openssl rand -hex 24)"

log "1. a new password into $secret"
in_namespace patch secret "$secret" --type merge -p "{\"stringData\":{\"password\":\"$new\"}}" >/dev/null

log "2. CloudNativePG changes the role's password to match"
for _ in $(seq 1 60); do
  [[ "$(signs_in "$new")" == 1 ]] && break
  sleep 2
done
[[ "$(signs_in "$new")" == 1 ]] || fail "idleo_app doesn't sign in with the new password after 2 minutes"
[[ "$(signs_in "$old")" != 1 ]] || fail "the old password still signs in"
log "PASS: the new password signs in over TLS, the old one is refused"

log "3. the control plane restarts on the new password"
for deployment in $(in_namespace get deployments -o name | grep 'control-plane' | grep -v canary); do
  in_namespace rollout restart "$deployment" >/dev/null
  # Ready only once its readiness, which needs the database, is UP on every new pod.
  in_namespace rollout status "$deployment" --timeout=300s >/dev/null ||
    fail "$deployment isn't ready after the rotation"
done
log "PASS: every control plane is ready on the new password"
