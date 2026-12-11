#!/usr/bin/env bash
# Runs a command on production's cluster, over the private network (docs/runbooks/going-online.md): it opens the way there,
# runs the command and closes it again.
#
#   scripts/go-online/cluster.sh kubectl -n idleo get pods
#   OPERATOR=<handle> scripts/go-online/cluster.sh scripts/k8s/ops.sh create-invites --count 5 --note "pilot hosts"
#   scripts/go-online/cluster.sh ssh                         a root shell on the server itself
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
(($# > 0)) || { sed -n '2,7p' "$0"; exit 2; }
if [[ "$1" == ssh && $# == 1 ]]; then
  address="$(server_private_address)"
  [[ -n "$address" ]] || stop "the server isn't on this machine's Tailscale network: is Tailscale on here, and signed in?"
  exec ssh "${ssh_options[@]}" "root@$address"
fi
[[ -s "$server_kubeconfig" ]] || stop "there's no way in to production's cluster yet: launch.sh makes it"
export KUBECONFIG="$server_kubeconfig" IDLEO_CLUSTER=production
trap close_tunnel EXIT
open_tunnel
"$@"
