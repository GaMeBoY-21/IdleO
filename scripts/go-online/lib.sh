# What the scripts that put production online share (docs/runbooks/going-online.md): where its keys and state are, and how
# to reach its server. Source it; don't run it.
# shellcheck shell=bash

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# Everything secret about production that this machine holds: the keys file, OpenTofu's encrypted state, the certificates
# and the server's SSH key. Gitignored, and read by these scripts alone. The rehearsal (rehearse.sh) has its own.
online="${IDLEO_ONLINE:-$root/private/go-online}"
keys_file="$online/keys.env"
# Where the server's folder of the repository is: a copy, in the rehearsal.
cluster_folder="$root/deploy/clusters/production"

say() { printf 'go-online: %s\n' "$*"; }
stop() { printf 'go-online: STOPPED: %s\n' "$*" >&2; exit 1; }

# The domain, from the one place it's written (ADR 0069).
domain() { sed -n 's/^IDLEO_DOMAIN=//p' "$root/deploy/domain.env"; }

# Whose server production runs on, from the one place it's written (ADR 0080): aws or digitalocean.
provider() {
  local chosen
  chosen="$(sed -n 's/^IDLEO_SERVER_PROVIDER=//p' "$root/deploy/domain.env")"
  case "$chosen" in
    aws | digitalocean) printf '%s\n' "$chosen" ;;
    *) stop "IDLEO_SERVER_PROVIDER in deploy/domain.env must be aws or digitalocean, not \"$chosen\"" ;;
  esac
}

# The value of $1 in the file $2 (the keys file when not given), without the quotes round it; nothing if it isn't there. The
# file is read, never run.
key() {
  local file="${2:-$keys_file}"
  [[ -f "$file" ]] || return 0
  sed -n "s/^[[:space:]]*$1=//p" "$file" | tail -1 |
    sed -e 's/[[:space:]]*$//' -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'\$/\1/"
}

# This machine's own made-up secrets (passwords, sealing keys): $1, made by the command in the rest the first time and kept.
# They are in production's Secrets once launch.sh has run; losing the file loses nothing the cluster doesn't hold.
made() {
  local name="$1" value file="$online/made.env"
  shift
  value="$(key "$name" "$file")"
  if [[ -z "$value" ]]; then
    value="$("$@")" || return 1
    (umask 077 && printf '%s=%s\n' "$name" "$value" >>"$file")
  fi
  printf '%s\n' "$value"
}

# Before anything secret is written there.
private_folder() {
  mkdir -p "$online"
  chmod 700 "$online"
  [[ -n "${IDLEO_ONLINE:-}" ]] || git -C "$root" check-ignore -q "$online/probe" ||
    stop "refusing to write keys: $online isn't gitignored"
}

# The server over the private network. Its name there is its own (infra/server.tf).
server_name=idleo-production
tailscale_cli() {
  local candidate
  for candidate in tailscale /Applications/Tailscale.app/Contents/MacOS/Tailscale; do
    command -v "$candidate" >/dev/null 2>&1 && { "$candidate" "$@"; return; }
  done
  return 127
}
server_private_address() { tailscale_cli ip -4 "$server_name" 2>/dev/null | head -1; }

ssh_key="$online/ssh/server"
# A connection the network dropped is given up on after a minute, not waited for.
ssh_options=(-i "$ssh_key" -o IdentitiesOnly=yes -o BatchMode=yes -o ConnectTimeout=10
  -o ServerAliveInterval=15 -o ServerAliveCountMax=4
  -o StrictHostKeyChecking=accept-new -o "UserKnownHostsFile=$online/ssh/known_hosts" -o HostKeyAlias="$server_name")
on_server() {
  local address
  # The rehearsal's server is a container on this machine.
  if [[ -n "${IDLEO_SERVER_EXEC:-}" ]]; then
    $IDLEO_SERVER_EXEC "$@"
    return
  fi
  address="$(server_private_address)"
  [[ -n "$address" ]] || stop "the server isn't on this machine's Tailscale network: is Tailscale on here, and signed in?"
  # Quoted for the server's shell, so that it reads the same words.
  ssh "${ssh_options[@]}" "root@$address" "$(printf '%q ' "$@")"
}

# The Kubernetes API, which listens to the private network alone, through SSH. Everything after uses this kubeconfig.
server_kubeconfig="$online/kubeconfig"
tunnel_port="${IDLEO_TUNNEL_PORT:-16443}"
tunnel_socket="/tmp/idleo-production-$(id -u).ssh"
open_tunnel() {
  local address
  ssh -S "$tunnel_socket" -O check "$server_name" >/dev/null 2>&1 && return 0
  address="$(server_private_address)"
  [[ -n "$address" ]] || stop "the server isn't on this machine's Tailscale network: is Tailscale on here, and signed in?"
  rm -f "$tunnel_socket"
  ssh "${ssh_options[@]}" -f -N -M -S "$tunnel_socket" -o ExitOnForwardFailure=yes \
    -L "127.0.0.1:$tunnel_port:127.0.0.1:6443" "root@$address" ||
    stop "no SSH to the server at its private address"
}
# While something waits on the cluster: the way there again, if this machine's network dropped it meanwhile.
keep_tunnel() {
  [[ ! -s "$server_kubeconfig" ]] || (open_tunnel) >/dev/null 2>&1 || true
}
close_tunnel() { ssh -S "$tunnel_socket" -O exit "$server_name" >/dev/null 2>&1 || true; }

# What scripts/release/ uploads to production's release feed with: the releases bucket and its own key, which OpenTofu made.
to_the_feed() {
  local made_by_tofu
  [[ -r "${IDLEO_RELEASE_KEY:-}" ]] || stop "set IDLEO_RELEASE_KEY to where the private release key is"
  made_by_tofu="$("$root/scripts/go-online/tofu.sh" output -json r2)" || stop "OpenTofu has made no buckets yet: run scripts/go-online/launch.sh"
  from_tofu() { jq -er "$1" <<<"$made_by_tofu" || stop "OpenTofu made no $1: run scripts/go-online/launch.sh"; }
  IDLEO_RELEASE_S3_ENDPOINT="$(from_tofu .endpoint)"
  IDLEO_RELEASE_S3_BUCKET="$(from_tofu .buckets.releases)"
  IDLEO_RELEASE_S3_ACCESS_KEY_ID="$(from_tofu .keys.releases.access_key_id)"
  IDLEO_RELEASE_S3_SECRET_ACCESS_KEY="$(from_tofu .keys.releases.secret_access_key)"
  export IDLEO_RELEASE_KEY IDLEO_RELEASE_S3_ENDPOINT IDLEO_RELEASE_S3_BUCKET IDLEO_RELEASE_S3_ACCESS_KEY_ID IDLEO_RELEASE_S3_SECRET_ACCESS_KEY
}
