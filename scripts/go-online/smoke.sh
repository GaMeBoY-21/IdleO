#!/usr/bin/env bash
# The smoke test on production's own addresses (docs/runbooks/going-online.md): the four sites and the API over HTTPS,
# sign-in on each site in a real browser, and one short job on a machine of GitHub's that dials in over gRPC, its output
# downloaded. About ten minutes, most of it GitHub building the agent.
#
#   scripts/go-online/smoke.sh                     everything
#   scripts/go-online/smoke.sh sites               one part: sites, sign-in or job
#   scripts/go-online/smoke.sh sites sign-in closed   with every country closed (launch.sh --closed)
#
# The job takes two bookings an hour at most: the smoke test's own account is held to a new renter's limit for its first day.
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"
if [[ $# == 0 || "$*" == *job* || "$*" == *sign-in* ]]; then
  trap close_tunnel EXIT
  open_tunnel
fi
if [[ $# == 0 || "$*" == *sign-in* ]]; then
  # The web app's own Node, pnpm and browser (web/package.json).
  . scripts/lib/toolchains.sh
  (cd web && pnpm install --frozen-lockfile && pnpm exec playwright install chromium) >/dev/null || stop "the browser for the sign-in check didn't install"
fi
PYTHONDONTWRITEBYTECODE=1 python3 scripts/go-online/smoke.py "$@"
