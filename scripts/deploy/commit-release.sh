#!/usr/bin/env bash
# Commits a release straight to main (ADR 0064), from a workflow, as the deploy app:
# deploy/clusters/<env>/idleo/release.yaml, already written (scripts/deploy/release.py) and verified
# (verify-release.sh), and nothing else with it.
#
#   GH_TOKEN=<the deploy app's token> DEPLOY_APP_SLUG=<its slug> scripts/deploy/commit-release.sh <env> <message>
#
# The deploy app's token (actions/create-github-app-token, in the images and promote workflows) can write this
# repository's contents and nothing else; a push with it starts main's push suites, as a person's does (one with GitHub
# Actions' own token would start none). If main moved since the checkout, the commit is rebased onto it and pushed
# again, up to five times. Never forced.
set -euo pipefail
cd "$(dirname "$0")/../.."
fail() { printf 'deploy: %s\n' "$*" >&2; exit 1; }
[[ $# -eq 2 ]] || fail "usage: $0 <env> <message>"
[[ -n "${DEPLOY_APP_SLUG:-}" ]] || fail "DEPLOY_APP_SLUG isn't set: run this with the deploy app's token"
environment="$1" message="$2"
release="deploy/clusters/$environment/idleo/release.yaml"

if git diff --quiet -- "$release"; then
  echo "deploy: $environment already runs this release; nothing to commit"
  exit 0
fi
# The app's own commit identity, as GitHub shows its bot user, for this checkout only.
bot="${DEPLOY_APP_SLUG}[bot]"
git config user.name "$bot"
git config user.email "$(gh api "/users/$bot" --jq .id)+$bot@users.noreply.github.com"
git add -- "$release"
git commit -q -m "$message"
# The app's token goes with each fetch and push only, as actions/checkout sends its own, and is never kept in the
# checkout's git config.
auth="$(printf 'x-access-token:%s' "$GH_TOKEN" | base64 | tr -d '\n')"
as_app() { git -c "http.https://github.com/.extraheader=AUTHORIZATION: basic $auth" "$@"; }
for attempt in 1 2 3 4 5; do
  if as_app push -q origin HEAD:main; then
    echo "deploy: pushed $(git rev-parse --short HEAD), \"$message\", to main"
    exit 0
  fi
  echo "deploy: main moved (attempt $attempt); rebasing onto it"
  sleep $((attempt * 5))
  as_app pull -q --rebase origin main || { git rebase --abort 2>/dev/null || true; fail "couldn't rebase onto main"; }
done
fail "main kept moving: \"$message\" wasn't pushed"
