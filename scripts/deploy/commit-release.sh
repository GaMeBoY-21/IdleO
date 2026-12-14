#!/usr/bin/env bash
# Commits the releases straight to main (ADR 0064), from the images workflow, as the deploy app: staging's and
# production's deploy/clusters/<env>/idleo/release.yaml, already written (scripts/deploy/release.py) and verified
# (verify-release.sh), in one commit and nothing else with them.
#
#   GH_TOKEN=<the deploy app's token> DEPLOY_APP_SLUG=<its slug> COMMIT=<the build pinned> \
#     scripts/deploy/commit-release.sh <message>
#
# The deploy app's token (actions/create-github-app-token) can write this repository's contents and nothing else; a push
# with it starts main's push suites, as a person's does (one with GitHub Actions' own token would start none). If main
# moved since the checkout, the commit is rebased onto it and pushed again, up to five times. Never forced.
#
# A deploy never moves an environment back: before each push, the release main's production runs must be COMMIT itself
# (nothing to do) or an ancestor of it. If main already runs a newer build, this one stops without a push.
set -euo pipefail
cd "$(dirname "$0")/../.."
fail() { printf 'deploy: %s\n' "$*" >&2; exit 1; }
[[ $# -eq 1 ]] || fail "usage: $0 <message>"
[[ -n "${DEPLOY_APP_SLUG:-}" ]] || fail "DEPLOY_APP_SLUG isn't set: run this with the deploy app's token"
[[ "${COMMIT:-}" =~ ^[0-9a-f]{40}$ ]] || fail "COMMIT isn't the full hash of the build being pinned"
message="$1"
releases=(deploy/clusters/staging/idleo/release.yaml deploy/clusters/production/idleo/release.yaml)

if git diff --quiet -- "${releases[@]}"; then
  echo "deploy: both environments already run this release; nothing to commit"
  exit 0
fi
# The app's own commit identity, as GitHub shows its bot user, for this checkout only.
bot="${DEPLOY_APP_SLUG}[bot]"
git config user.name "$bot"
git config user.email "$(gh api "/users/$bot" --jq .id)+$bot@users.noreply.github.com"
git add -- "${releases[@]}"
git commit -q -m "$message"
# The app's token goes with each fetch and push only, as actions/checkout sends its own, and is never kept in the
# checkout's git config.
auth="$(printf 'x-access-token:%s' "$GH_TOKEN" | base64 | tr -d '\n')"
as_app() { git -c "http.https://github.com/.extraheader=AUTHORIZATION: basic $auth" "$@"; }
# Whether main's production release is older than COMMIT; exits the script when it isn't.
moves_forward() {
  as_app fetch -q origin main
  local live
  live="$(git show FETCH_HEAD:deploy/clusters/production/idleo/release.yaml | sed -n 's/^      tag: "\([0-9a-f]\{40\}\)"$/\1/p')"
  [[ -n "$live" ]] || fail "can't read the release main's production runs"
  if [[ "$live" == "$COMMIT" ]]; then
    echo "deploy: main already runs ${COMMIT:0:7}; nothing to commit"
    exit 0
  fi
  if git merge-base --is-ancestor "$COMMIT" "$live"; then
    echo "deploy: main already runs ${live:0:7}, newer than ${COMMIT:0:7}; never moving back"
    exit 0
  fi
  git merge-base --is-ancestor "$live" "$COMMIT" || fail "${COMMIT:0:7} doesn't descend from ${live:0:7}, the release main runs"
}
for attempt in 1 2 3 4 5; do
  moves_forward
  if as_app push -q origin HEAD:main; then
    echo "deploy: pushed $(git rev-parse --short HEAD), \"$message\", to main"
    exit 0
  fi
  echo "deploy: main moved (attempt $attempt); rebasing onto it"
  sleep $((attempt * 5))
  moves_forward
  as_app pull -q --rebase origin main || { git rebase --abort 2>/dev/null || true; fail "couldn't rebase onto main"; }
done
fail "main kept moving: \"$message\" wasn't pushed"
