#!/usr/bin/env bash
# Publishes the oldest Windows and NVIDIA drivers a laptop may host on (ADR 0088) to the release feed:
# agent/distro/host-minimums.json as it is, signed with the release key like the blocklist, as stable/host-minimums.json and
# stable/host-minimums.json.sig. Connected agents get it within minutes and look at their laptop at once; setup reads it too.
# docs/runbooks/host-minimums.md says when and how the file is changed.
#
#   scripts/release/host-minimums.sh --dev       development: the development key and local MinIO
#   scripts/release/host-minimums.sh             production: the key at $IDLEO_RELEASE_KEY, R2
#
# Production needs what scripts/release/blocklist.sh does; scripts/go-online/host-minimums.sh works it out.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$(pwd)"
dev=false
while (($# > 0)); do
  case "$1" in
    --dev) dev=true ;;
    *) echo "host-minimums: unknown option $1" >&2; exit 2 ;;
  esac
  shift
done
# shellcheck source=scripts/lib/release-feed.sh
. "$root/scripts/lib/release-feed.sh"
release_feed "$dev"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cp "$root/agent/distro/host-minimums.json" "$work/host-minimums.json"
publish_list "$work/host-minimums.json" verify-minimums
echo "host-minimums: published stable/host-minimums.json to $IDLEO_RELEASE_S3_ENDPOINT"
