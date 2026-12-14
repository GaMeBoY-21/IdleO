#!/usr/bin/env bash
# Production's Secrets (docs/runbooks/deploying.md, "Secrets"): each made from the keys file, what OpenTofu made and what
# this machine made up, encrypted with SOPS for production's age key into deploy/clusters/production/secrets/, and listed
# there. One whose values haven't changed is left as it is, so running it again changes nothing. launch.sh runs it; after
# changing a key, run it by itself, commit what it wrote and push.
#
#   scripts/go-online/secrets.sh
#
# The plain values are only ever in a folder of their own under private/go-online/, gone by the end.
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
private_folder
cd "$root"
for tool in kubectl sops jq openssl python3; do command -v "$tool" >/dev/null || stop "$tool isn't installed: brew install $tool"; done
grep -q 'deploy/clusters/production/secrets' .sops.yaml || stop "there's no production age key: run scripts/deploy/age-key.sh production"
[[ -s "$online/ca/server-chain.pem" ]] || stop "there are no certificates: run scripts/go-online/certificates.sh"
[[ -s agent/release-keys/release.pub ]] || stop "there's no release key: agent/release-keys/release.pub is empty (scripts/release/new-release-key.sh)"
# With it, what's already there can be read, and left alone when it's the same.
export SOPS_AGE_KEY_FILE="$root/private/age/production.agekey"

umask 077
work="$(mktemp -d "$online/secrets.XXXXXX")"
trap 'rm -rf "${work:?}"' EXIT
# What tofu.sh output says; the rehearsal has a file of it instead.
if [[ -n "${IDLEO_TOFU_OUTPUT:-}" ]]; then cat "$IDLEO_TOFU_OUTPUT"; else "$root/scripts/go-online/tofu.sh" output -json; fi >"$work/tofu.json"
from_tofu() { jq -er ".r2.value.$1" "$work/tofu.json" || stop "OpenTofu made no $1: run scripts/go-online/tofu.sh apply"; }
typed() {
  local value
  value="$(key "$1")"
  [[ -n "$value" ]] || stop "$1 isn't in private/go-online/keys.env: run scripts/go-online/preflight.sh"
  printf '%s' "$value"
}
random_password() { openssl rand -hex 24; }
sealing_key() { openssl rand -base64 32; }

# The Secret $2 in namespace $1, whose files are in $work/$1.$2/ (one a key), of type $3.
secret() {
  local folder="$work/$1.$2" file="deploy/clusters/production/secrets/$1/${2#idleo-}.yaml"
  local plain="$work/$1.$2.yaml"
  kubectl create secret generic "$2" --namespace "$1" --type="${3:-Opaque}" --from-file="$folder" --dry-run=client -o json |
    jq 'del(.metadata.creationTimestamp)' >"$plain.json"
  # A changed password reaches the database's role at once, not at CloudNativePG's next look (docs/runbooks/secrets.md).
  if [[ "${3:-}" == kubernetes.io/basic-auth ]]; then
    jq '.metadata.labels = {"cnpg.io/reload": "true"}' "$plain.json" >"$plain.labelled" && mv "$plain.labelled" "$plain.json"
  fi
  if [[ -s "$file" ]] && sops decrypt --output-type json "$file" 2>/dev/null | jq -S . >"$plain.was" &&
    jq -S . "$plain.json" | cmp -s - "$plain.was"; then
    return 0
  fi
  python3 -c 'import json, sys, yaml; yaml.safe_dump(json.load(sys.stdin), sys.stdout, sort_keys=False)' <"$plain.json" >"$plain"
  sops encrypt --filename-override "$file" "$plain" >"$plain.sealed"
  mkdir -p "$(dirname "$file")"
  (umask 022 && cat "$plain.sealed" >"$file")
  say "wrote $file"
}
# The key $3 of that Secret, from standard input.
value() { mkdir -p "$work/$1.$2" && cat >"$work/$1.$2/$3"; }

# --- The database (ADR 0047) and Valkey (ADR 0048) ---
for user in migration application; do
  login=idleo_migration
  [[ "$user" == migration ]] || login=idleo_app
  printf '%s' "$login" | value idleo "idleo-database-$user" username
  made "DATABASE_$(tr '[:lower:]' '[:upper:]' <<<"$user")_PASSWORD" random_password | tr -d '\n' | value idleo "idleo-database-$user" password
  secret idleo "idleo-database-$user" kubernetes.io/basic-auth
done
made VALKEY_PASSWORD random_password | tr -d '\n' | value idleo idleo-valkey password
secret idleo idleo-valkey
from_tofu keys.backups.access_key_id | tr -d '\n' | value idleo idleo-backup-storage ACCESS_KEY_ID
from_tofu keys.backups.secret_access_key | tr -d '\n' | value idleo idleo-backup-storage ACCESS_SECRET_KEY
secret idleo idleo-backup-storage

# --- The control plane (docs/runbooks/deployment.md) ---
control_plane() { tr -d '\n' | value idleo idleo-control-plane "$1"; }
control_plane_file() { value idleo idleo-control-plane "$1" <"$2"; }
control_plane_file AGENT_GRPC_TLS_CERTIFICATE "$online/ca/server-chain.pem"
control_plane_file AGENT_GRPC_TLS_PRIVATE_KEY "$online/ca/server.key"
control_plane_file HOSTS_CA_ROOT_CERTIFICATE "$online/ca/root.pem"
control_plane_file HOSTS_CA_INTERMEDIATE_CERTIFICATE "$online/ca/intermediate.pem"
control_plane_file HOSTS_CA_INTERMEDIATE_PRIVATE_KEY "$online/ca/intermediate.key"
control_plane HOSTS_CA_INTERMEDIATE_PRIVATE_KEY_PASSWORD <"$online/ca/intermediate.pass"
control_plane IDLEO_RELEASE_PUBLIC_KEY <agent/release-keys/release.pub
made INVITE_CODE_KEY sealing_key | control_plane IDENTITY_INVITE_CODE_KEY
made ADMIN_TOTP_KEY sealing_key | control_plane IDENTITY_ADMIN_TOTP_KEY
made PAN_KEY sealing_key | control_plane PAYOUTS_PAN_KEY
made REGISTRY_TOKEN_KEY sealing_key | control_plane IMAGES_REGISTRY_TOKEN_KEY
made MESSAGING_SEAL_KEY sealing_key | control_plane MESSAGING_SEALKEY
project="$(typed FIREBASE_PROJECT_ID)"
printf 'https://securetoken.google.com/%s' "$project" | control_plane IDENTITY_ISSUERS_0_ISSUERURI
printf '%s' "$project" | control_plane IDENTITY_ISSUERS_0_AUDIENCE
[[ -s "$online/firebase-admin.json" ]] || stop "private/go-online/firebase-admin.json isn't there: run scripts/go-online/preflight.sh"
control_plane_file IDENTITY_PROVIDER_ADMIN_CREDENTIALS "$online/firebase-admin.json"
typed RESEND_API_KEY | control_plane MAIL_PASSWORD
typed RESEND_WEBHOOK_SECRET | control_plane NOTIFICATIONS_EMAIL_WEBHOOK_SECRET
typed GRAFANA_OTLP_ENDPOINT | sed 's|/*$||' | control_plane OTLP_ENDPOINT
typed GRAFANA_OTLP_AUTHORIZATION | control_plane OTLP_AUTHORIZATION
typed GRIEVANCE_NAME | control_plane LEGAL_GRIEVANCE_NAME
typed GRIEVANCE_EMAIL | control_plane LEGAL_GRIEVANCE_EMAIL
typed GRIEVANCE_POSTAL_ADDRESS | control_plane LEGAL_GRIEVANCE_POSTAL_ADDRESS
# R2: each use its own bucket and its own key (infra/r2.tf).
storage() {
  from_tofu endpoint | control_plane "$1_ENDPOINT"
  from_tofu "buckets.$2" | control_plane "$1_BUCKET"
  from_tofu "keys.\"$3\".access_key_id" | control_plane "$1_ACCESS_KEY_ID"
  from_tofu "keys.\"$3\".secret_access_key" | control_plane "$1_SECRET_ACCESS_KEY"
}
storage SESSIONS_STORAGE sessions sessions
typed CLOUDFLARE_ACCOUNT_ID | control_plane SESSIONS_STORAGE_R2_ACCOUNT_ID
from_tofu agents_keys_token | control_plane SESSIONS_STORAGE_R2_API_TOKEN
storage HOSTS_RELEASES releases releases-read
storage AUDIT_OFFSITE audit audit
storage BACKUPS_STORAGE backups backups-read
printf production | control_plane BACKUPS_STORAGE_PREFIX
secret idleo idleo-control-plane

# --- Flux and the monitoring (ADR 0046) ---
from_tofu endpoint | tr -d '\n' | value flux-system r2-backups R2_BACKUPS_ENDPOINT
from_tofu buckets.backups | tr -d '\n' | value flux-system r2-backups R2_BACKUPS_BUCKET
secret flux-system r2-backups
typed GRAFANA_PROMETHEUS_URL | value flux-system grafana-cloud-metrics GRAFANA_CLOUD_PROMETHEUS_URL
typed GRAFANA_PROMETHEUS_USER | value flux-system grafana-cloud-metrics GRAFANA_CLOUD_PROMETHEUS_USER
secret flux-system grafana-cloud-metrics
typed GITHUB_STATUS_TOKEN | value flux-system github-commit-status token
secret flux-system github-commit-status
typed GRAFANA_PROMETHEUS_TOKEN | value monitoring grafana-cloud-metrics GRAFANA_CLOUD_PROMETHEUS_TOKEN
secret monitoring grafana-cloud-metrics

# Each folder's list, which is every file in it.
umask 022
for folder in flux-system idleo monitoring; do
  python3 - "deploy/clusters/production/secrets/$folder" <<'PY'
import os, re, sys
path = os.path.join(sys.argv[1], "kustomization.yaml")
files = sorted(f for f in os.listdir(sys.argv[1]) if f.endswith(".yaml") and f != "kustomization.yaml")
text = open(path).read()
listed = re.sub(r"resources:.*", "resources:\n" + "".join(f"  - {f}\n" for f in files), text, flags=re.S)
if listed != text:
    open(path, "w").write(listed)
PY
done
say "production's Secrets are up to date"
