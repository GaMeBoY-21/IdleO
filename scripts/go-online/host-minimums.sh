#!/usr/bin/env bash
# Publishes the oldest Windows and NVIDIA drivers a laptop may host on to production's feed (docs/runbooks/host-minimums.md):
# scripts/release/host-minimums.sh, with the feed's own address, bucket and key, which it works out from OpenTofu.
#
#   IDLEO_RELEASE_KEY=/Volumes/USB/idleo-release.key scripts/go-online/host-minimums.sh
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"
to_the_feed
scripts/release/host-minimums.sh "$@"
