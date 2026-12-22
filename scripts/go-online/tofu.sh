#!/usr/bin/env bash
# OpenTofu on infra/ (ADR 0069), from its own image, pinned, so nothing needs installing:
#
#   scripts/go-online/tofu.sh plan                what would change
#   scripts/go-online/tofu.sh apply               what launch.sh runs; safe to run again
#   scripts/go-online/tofu.sh output              what it made
#   scripts/go-online/tofu.sh check               validate, and plan each provider's server against made-up keys: no
#                                                 account, nothing kept
#   scripts/go-online/tofu.sh user-data           the server's cloud-init as it would be sent
#
# The keys come from private/go-online/keys.env; the state, encrypted, stays beside it.
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
image=ghcr.io/opentofu/opentofu:1.13.11@sha256:5223c0208298aa2af371ed072cb2401b60823c5508e56060d0b89d60c19a691f
command="${1:-}"
[[ -n "$command" ]] || { sed -n '2,12p' "$0"; exit 2; }
shift
docker info >/dev/null 2>&1 || stop "Docker isn't running: start Docker Desktop, then run this again"

case "$command" in
  check | user-data)
    state="$(mktemp -d)"
    trap 'rm -rf "$state"' EXIT
    export TF_VAR_made_up_keys=true TF_VAR_cloudflare_api_token="$(printf '%040d' 0)"
    export TF_VAR_cloudflare_account_id=00000000000000000000000000000000 TF_VAR_cloudflare_zone_id=00000000000000000000000000000000
    export TF_VAR_state_passphrase=placeholder-placeholder
    export TF_VAR_ssh_public_key='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPlaceholderPlaceholderPlaceholderPlaceholder placeholder'
    export TF_VAR_token_permissions='{"r2_bucket_write":"0","r2_bucket_read":"0","r2_write":"0","pages_write":"0"}'
    ;;
  *)
    private_folder
    state="$online/tofu"
    mkdir -p "$state"
    provider="$(provider)" || exit 1
    # The chosen provider's keys alone: the other's are neither needed nor handed over.
    case "$provider" in
      aws) server_keys=(AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY ALERTS_TO) ;;
      digitalocean) server_keys=(DIGITALOCEAN_TOKEN) ;;
    esac
    for name in "${server_keys[@]}" CLOUDFLARE_API_TOKEN CLOUDFLARE_ACCOUNT_ID; do
      [[ -n "$(key "$name")" ]] || stop "$name isn't in private/go-online/keys.env: run scripts/go-online/preflight.sh"
    done
    for name in "${server_keys[@]}"; do
      export "TF_VAR_$(tr '[:upper:]' '[:lower:]' <<<"$name")=$(key "$name")"
    done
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
    export TF_VAR_cloudflare_api_token TF_VAR_cloudflare_account_id TF_VAR_cloudflare_zone_id \
      TF_VAR_state_passphrase TF_VAR_ssh_public_key TF_VAR_token_permissions
    ;;
esac
# Named, never given: their values stay out of the process list.
pass=()
name_variables() {
  local name
  pass=()
  for name in $(compgen -e | grep '^TF_VAR_'); do pass+=(-e "$name"); done
}
name_variables
# What check lays over deploy/domain.env, to plan each provider in turn; nothing otherwise.
overlay=()
terminal=()
[[ -t 0 && -t 1 ]] && terminal=(-t)
# The providers' plugins, about 200 MB, kept once for every run: check (and launch.sh --dry-run) brings them before launch
# day. Each is still checked against infra/.terraform.lock.hcl.
plugins="$root/private/tofu-plugins"
mkdir -p "$plugins"
tofu() {
  docker run --rm -i ${terminal[@]+"${terminal[@]}"} --user "$(id -u):$(id -g)" -e HOME=/state -e TF_DATA_DIR=/state/data "${pass[@]}" \
    -e TF_PLUGIN_CACHE_DIR=/plugins -v "$plugins:/plugins" \
    -v "$root/infra:/repo/infra:ro" -v "$root/deploy:/repo/deploy:ro" -v "$root/ops/backup:/repo/ops/backup:ro" ${overlay[@]+"${overlay[@]}"} \
    -v "$state:/state" -w /repo/infra "$image" "$@"
}
tofu init -input=false -no-color -lockfile=readonly -backend-config=path=/state/production.tfstate >"$state/init.log" 2>&1 ||
  { tail -20 "$state/init.log" >&2; stop "OpenTofu couldn't start"; }

case "$command" in
  check)
    tofu fmt -check -recursive
    tofu validate -no-color
    # The one line of deploy/domain.env that chooses, for each in turn, and only that provider's keys.
    for provider in aws digitalocean; do
      sed "s/^IDLEO_SERVER_PROVIDER=.*/IDLEO_SERVER_PROVIDER=$provider/" "$root/deploy/domain.env" >"$state/domain.env"
      overlay=(-v "$state/domain.env:/repo/deploy/domain.env:ro")
      unset TF_VAR_aws_access_key_id TF_VAR_aws_secret_access_key TF_VAR_alerts_to TF_VAR_digitalocean_token
      case "$provider" in
        aws) export TF_VAR_aws_access_key_id=placeholder TF_VAR_aws_secret_access_key=placeholder TF_VAR_alerts_to=alerts@example.com ;;
        digitalocean) export TF_VAR_digitalocean_token=placeholder ;;
      esac
      name_variables
      tofu plan -input=false -no-color -lock=false >"$state/plan.log" 2>&1 ||
        { tail -30 "$state/plan.log" >&2; stop "the plan for $provider failed"; }
      planned="$(grep '^Plan:' "$state/plan.log")"
      # One server, and the chosen provider's: the other's would be made, and charged for, unseen.
      servers="$(grep -oE '^  # (aws_instance|digitalocean_droplet)\.production\[0\] will be created$' "$state/plan.log" | sed -E 's/^  # ([a-z_]+).*/\1/')"
      case "$provider:$servers" in
        aws:aws_instance | digitalocean:digitalocean_droplet) printf '%s: %s\n' "$provider" "$planned" ;;
        *) stop "the plan for $provider makes ${servers:-no server}" ;;
      esac
    done
    ;;
  user-data)
    # A one-line JSON string of it, as the console prints it, made the file it is.
    terminal=()
    tofu console -state=/state/console.tfstate <<<'base64encode(local.user_data)' | tr -d '"' | python3 -c 'import base64, sys; sys.stdout.write(base64.b64decode(sys.stdin.read()).decode())'
    ;;
  *) tofu "$command" "$@" ;;
esac
