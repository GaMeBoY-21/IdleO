#!/usr/bin/env bash
# OpenTofu on infra/ (ADR 0069), from its own image, pinned, so nothing needs installing:
#
#   scripts/go-online/tofu.sh plan                what would change
#   scripts/go-online/tofu.sh apply               what launch.sh runs; safe to run again
#   scripts/go-online/tofu.sh output              what it made
#   scripts/go-online/tofu.sh check               validate and plan against made-up keys: no account, nothing kept
#   scripts/go-online/tofu.sh user-data           the server's cloud-init as it would be sent
#
# The keys come from private/go-online/keys.env; the state, encrypted, stays beside it.
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
image=ghcr.io/opentofu/opentofu:1.13.11@sha256:5223c0208298aa2af371ed072cb2401b60823c5508e56060d0b89d60c19a691f
command="${1:-}"
[[ -n "$command" ]] || { sed -n '2,11p' "$0"; exit 2; }
shift
docker info >/dev/null 2>&1 || stop "Docker isn't running: start Docker Desktop, then run this again"

case "$command" in
  check | user-data)
    state="$(mktemp -d)"
    trap 'rm -rf "$state"' EXIT
    export TF_VAR_digitalocean_token=placeholder TF_VAR_cloudflare_api_token=placeholder0placeholder0placeholder0plac
    export TF_VAR_cloudflare_account_id=00000000000000000000000000000000 TF_VAR_cloudflare_zone_id=00000000000000000000000000000000
    export TF_VAR_state_passphrase=placeholder-placeholder
    export TF_VAR_ssh_public_key='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPlaceholderPlaceholderPlaceholderPlaceholder placeholder'
    export TF_VAR_token_permissions='{"r2_bucket_write":"0","r2_bucket_read":"0","r2_write":"0","pages_write":"0"}'
    ;;
  *)
    private_folder
    state="$online/tofu"
    mkdir -p "$state"
    for name in DIGITALOCEAN_TOKEN CLOUDFLARE_API_TOKEN CLOUDFLARE_ACCOUNT_ID; do
      [[ -n "$(key "$name")" ]] || stop "$name isn't in private/go-online/keys.env: run scripts/go-online/preflight.sh"
    done
    TF_VAR_digitalocean_token="$(key DIGITALOCEAN_TOKEN)"
    TF_VAR_cloudflare_api_token="$(key CLOUDFLARE_API_TOKEN)"
    TF_VAR_cloudflare_account_id="$(key CLOUDFLARE_ACCOUNT_ID)"
    TF_VAR_state_passphrase="$(made STATE_PASSPHRASE openssl rand -hex 24)"
    if [[ ! -s "$ssh_key" ]]; then
      mkdir -p "$(dirname "$ssh_key")"
      ssh-keygen -q -t ed25519 -N '' -C idleo-production -f "$ssh_key"
    fi
    TF_VAR_ssh_public_key="$(cat "$ssh_key.pub")"
    TF_VAR_cloudflare_zone_id="$(python3 "$root/scripts/go-online/accounts.py" zone "$keys_file")" ||
      stop "Cloudflare has no zone for $(domain): run scripts/go-online/preflight.sh"
    TF_VAR_token_permissions="$(python3 "$root/scripts/go-online/accounts.py" permissions "$keys_file")" ||
      stop "Cloudflare didn't list its token permissions: run scripts/go-online/preflight.sh"
    export TF_VAR_digitalocean_token TF_VAR_cloudflare_api_token TF_VAR_cloudflare_account_id TF_VAR_cloudflare_zone_id \
      TF_VAR_state_passphrase TF_VAR_ssh_public_key TF_VAR_token_permissions
    ;;
esac
# Named, never given: their values stay out of the process list.
pass=()
for name in $(compgen -e | grep '^TF_VAR_'); do pass+=(-e "$name"); done
terminal=()
[[ -t 0 && -t 1 ]] && terminal=(-t)
tofu() {
  docker run --rm -i ${terminal[@]+"${terminal[@]}"} --user "$(id -u):$(id -g)" -e HOME=/state -e TF_DATA_DIR=/state/data "${pass[@]}" \
    -v "$root/infra:/repo/infra:ro" -v "$root/deploy:/repo/deploy:ro" -v "$root/ops/backup:/repo/ops/backup:ro" \
    -v "$state:/state" -w /repo/infra "$image" "$@"
}
tofu init -input=false -no-color -lockfile=readonly -backend-config=path=/state/production.tfstate >"$state/init.log" 2>&1 ||
  { tail -20 "$state/init.log" >&2; stop "OpenTofu couldn't start"; }

case "$command" in
  check)
    tofu fmt -check -recursive
    tofu validate -no-color
    tofu plan -input=false -no-color -lock=false >"$state/plan.log" 2>&1 ||
      { tail -30 "$state/plan.log" >&2; stop "the plan failed"; }
    grep '^Plan:' "$state/plan.log"
    ;;
  user-data)
    # A one-line JSON string of it, as the console prints it, made the file it is.
    terminal=()
    tofu console -state=/state/console.tfstate <<<'base64encode(local.user_data)' | tr -d '"' | python3 -c 'import base64, sys; sys.stdout.write(base64.b64decode(sys.stdin.read()).decode())'
    ;;
  *) tofu "$command" "$@" ;;
esac
