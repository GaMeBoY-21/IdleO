#!/usr/bin/env bash
# Opens the pull request that deploys a release (ADR 0046), from a workflow, as the deploy app:
# deploy/clusters/<env>/idleo/release.yaml, already written (scripts/deploy/release.py), committed on a branch of its
# own and nothing else with it. An older open pull request for the same environment is closed as superseded.
#
#   GH_TOKEN=<the deploy app's token> DEPLOY_APP_SLUG=<its slug> [CHECKS_TOKEN=<a token that reads checks>] \
#     scripts/deploy/open-pull-request.sh <env> <branch> <title> <body file> [--merge-when-green]
#
# The deploy app's token (actions/create-github-app-token, in the images and promote workflows) can write contents
# and pull requests on this repository and nothing else. A pull request it opens starts its own checks, as a person's
# does (one opened with GitHub Actions' own token would start none). With --merge-when-green, this script waits for
# every one of them (CHECKS_TOKEN reads them, the workflow's own token, since the app's can't), then merges by rebase;
# a check that fails or doesn't finish within DEPLOY_CHECKS_MINUTES (40) fails the job and leaves the pull request
# open. Main has no required checks (ADR 0044), so GitHub's auto-merge is refused: the waiting is done here. Without
# the flag, a person reviews and merges it.
set -euo pipefail
cd "$(dirname "$0")/../.."
fail() { printf 'deploy: %s\n' "$*" >&2; exit 1; }
[[ $# -ge 4 ]] || fail "usage: $0 <env> <branch> <title> <body file> [--merge-when-green]"
[[ -n "${DEPLOY_APP_SLUG:-}" ]] || fail "DEPLOY_APP_SLUG isn't set: run this with the deploy app's token"
environment="$1" branch="$2" title="$3" body="$4"
merge=false
case "${5:-}" in
  --merge-when-green) merge=true ;;
  "") ;;
  *) fail "unknown option ${5}" ;;
esac
release="deploy/clusters/$environment/idleo/release.yaml"

if git diff --quiet -- "$release"; then
  echo "deploy: $environment already runs this release; nothing to open"
  exit 0
fi
# The app's own commit identity, as GitHub shows its bot user.
bot="${DEPLOY_APP_SLUG}[bot]"
git config user.name "$bot"
git config user.email "$(gh api "/users/$bot" --jq .id)+$bot@users.noreply.github.com"
git switch -c "$branch"
git add "$release"
git commit -q -m "$(tr '[:upper:]' '[:lower:]' <<<"${title:0:1}")${title:1}"
# The branch is this script's alone: a re-run of a failed job replaces what the last attempt pushed. The app's token goes
# with this one push only, as actions/checkout sends its own, and is never kept in the checkout's git config.
auth="$(printf 'x-access-token:%s' "$GH_TOKEN" | base64 | tr -d '\n')"
git -c "http.https://github.com/.extraheader=AUTHORIZATION: basic $auth" push -q --force origin "$branch"

url="$(gh pr create --base main --head "$branch" --title "$title" --body-file "$body")"
echo "deploy: opened $url"
for open in $(gh pr list --state open --json number,headRefName \
  --jq ".[] | select(.headRefName != \"$branch\" and (.headRefName | startswith(\"deploy/$environment-\"))) | .number"); do
  gh pr close "$open" --delete-branch --comment "Superseded by $url." >/dev/null
  echo "deploy: closed #$open, superseded"
done
[[ "$merge" == true ]] || exit 0

# The pull request's checks, as JSON: name and bucket (pass, fail, pending, skipping or cancel). gh exits 8 while any
# is pending, which isn't a failure here.
checks() {
  local answer status=0
  answer="$(GH_TOKEN="${CHECKS_TOKEN:-${GH_TOKEN:-}}" gh pr checks "$url" --json name,bucket 2>&1)" || status=$?
  if ((status == 0 || status == 8)); then
    printf '%s' "$answer"
  elif [[ "$answer" == *"no checks reported"* ]]; then
    # Before the first workflow has registered.
    printf '[]'
  else
    fail "couldn't read the checks on $url: $answer"
  fi
}
count() { checks | jq "[.[] | select($1)] | length"; }
still_open() { [[ "$(gh pr view "$url" --json state --jq .state)" == OPEN ]]; }
deadline=$((SECONDS + ${DEPLOY_CHECKS_MINUTES:-40} * 60))
while true; do
  # An assignment, so a failure to read the checks stops the script (set -e), as a condition's wouldn't.
  started="$(count true)"
  ((started == 0)) || break
  ((SECONDS < deadline)) || fail "no check started on $url; it isn't merged"
  sleep 10
done
# The workflows a pull request starts register within seconds of each other: give the slowest a moment to appear, so
# the waiting below can't finish before one of them has started.
sleep 60
while true; do
  if ! still_open; then
    echo "deploy: $url was closed (superseded by a newer release); nothing to merge"
    exit 0
  fi
  failed="$(checks | jq -r '.[] | select(.bucket == "fail" or .bucket == "cancel") | .name')"
  [[ -z "$failed" ]] || fail "a check failed on $url, so it isn't merged: ${failed//$'\n'/, }"
  pending="$(count '.bucket == "pending"')"
  ((pending > 0)) || break
  ((SECONDS < deadline)) || fail "$pending checks on $url didn't finish within ${DEPLOY_CHECKS_MINUTES:-40} minutes; it isn't merged"
  echo "deploy: waiting for $pending checks on $url"
  sleep 30
done
echo "deploy: every check on $url passed; merging"
gh pr merge "$url" --rebase --delete-branch
