#!/usr/bin/env bash
# Publishes the abuse blocklist to production's feed (docs/runbooks/abuse.md): scripts/release/blocklist.sh, with the feed's
# own address, bucket and key, which it works out from OpenTofu.
#
#   IDLEO_RELEASE_KEY=/Volumes/USB/idleo-release.key scripts/go-online/blocklist.sh [--additions builds.json]
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"
to_the_feed
scripts/release/blocklist.sh "$@"
