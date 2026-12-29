#!/usr/bin/env bash
# ./start.sh, as a person would use it, without a screen: start everything, wait until it says it's ready, open one
# screen on each site's development server in a browser (web/e2e/dev-servers.spec.ts), book one simulated session
# through the API as nikki@example.com and see it complete, then ./start.sh --stop from "another
# terminal", and check nothing it started is left (processes, containers, ports). CI runs it after the e2e
# (.github/workflows/e2e.yml); so does scripts/check-all.sh's e2e suite.
set -euo pipefail
. "$(dirname "$0")/../lib/quiet.sh"
quiet_entry start-check "$@"
set -- ${QUIET_ARGS[@]+"${QUIET_ARGS[@]}"}

cd "$(dirname "$0")/../.."
root="$(pwd)"
# pnpm and Node for the browser step, wherever this machine keeps them, as ./start.sh finds them.
# shellcheck source=scripts/lib/toolchains.sh
. "$root/scripts/lib/toolchains.sh"
out="$root/logs"
mkdir -p "$out"
fail() { printf 'start-check: FAIL: %s\n' "$*" >&2; exit 1; }
api=http://localhost:8080
sign_in=http://localhost:8099/idleo-local

# The same person signs in on three sites one after the other, so a code may be asked for again at once.
export IDENTITY_EMAIL_CODES_AGAIN_AFTER=0s
started=$SECONDS
./start.sh --no-browser --link-demo >"$out/start-check.log" 2>&1 &
start_pid=$!
cleanup() {
  ./start.sh --stop >/dev/null 2>&1 || true
  kill "$start_pid" 2>/dev/null || true
}
trap cleanup EXIT

deadline=$((SECONDS + ${START_CHECK_TIMEOUT:-1200}))
until grep -q "^start: ready" "$out/start-check.log"; do
  kill -0 "$start_pid" 2>/dev/null || fail "./start.sh stopped before it was ready: $(tail -5 "$out/start-check.log")"
  ((SECONDS < deadline)) || fail "./start.sh wasn't ready in time: $(tail -5 "$out/start-check.log")"
  sleep 2
done
ready_in=$((SECONDS - started))
for line in "Renter app" "Host site" "Website" "Link demo" "Mailpit" "Grafana" "Admin site" "nikki-low@example.com" "logs/"; do
  grep -q "$line" "$out/start-check.log" || fail "the ready block doesn't mention $line"
done

# Each site's development server, side by side, as a person opens them: one screen each, and every screen's code it
# fetches after, with no "504 Outdated Optimize Dep" and no "Something went wrong" (each keeps its own dependency
# cache, web/vite.config.ts).
(cd web && WEB_URL=http://localhost:3000 HOST_URL=http://localhost:3003 ADMIN_URL=http://localhost:3004 \
  SIGN_IN_URL="$sign_in" pnpm exec playwright test --project=dev-servers --reporter=line) >"$out/start-check-web.log" 2>&1 ||
  fail "a site's development server failed its screen; see logs/start-check-web.log"
grep -Eq '3 passed' "$out/start-check-web.log" || fail "the three sites' screens didn't all run; see logs/start-check-web.log"

token="$(curl -sf -X POST "$sign_in/token" -d grant_type=client_credentials -d client_id=nikki \
  -d client_secret=unused -d scope=openid -d "auth_time=$(date +%s)" | python3 -c 'import json, sys; print(json.load(sys.stdin)["access_token"])')"
[[ -n "$token" ]] || fail "no token for nikki"
session="$(curl -sf -X POST "$api/v1/sessions" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: start-check-$(date +%s)" \
  -d '{"templateId": "cuda-smoke-test", "maxPricePaisePerMin": 20, "maxSpendPaise": 1000}' |
  python3 -c 'import json, sys; print(json.load(sys.stdin)["id"])')" || fail "booking a session failed"
deadline=$((SECONDS + 180))
until [[ "$(curl -sf "$api/v1/sessions/$session" -H "Authorization: Bearer $token" |
  python3 -c 'import json, sys; s = json.load(sys.stdin); print(s["state"] if s["settled"] else "")')" == COMPLETED ]]; do
  ((SECONDS < deadline)) || fail "the simulated session $session didn't complete in 3 minutes"
  sleep 2
done

# The link demo (ADR 0032): its laptop asked to be linked and its approval page is in the ready block; approving it as
# nikki@example.com, the way the page's one button does, makes the host (pending) and the laptop connects by itself.
link_id="$(sed -n 's#.*/link/\([0-9a-f-]\{36\}\)/.*#\1#p' "$out/start-check.log" | head -1)"
[[ -n "$link_id" ]] || fail "the ready block doesn't give the link demo's approval address"
# The host it made is the one the approval names: an earlier run's laptop may carry the same name.
link_host="$(curl -sf -X POST "$api/v1/host-links/$link_id/approve" -H "Authorization: Bearer $token" \
  -H 'Content-Type: application/json' -d '{"name": "Link demo laptop", "batchPricePaisePerMin": 9}' |
  python3 -c 'import json, sys; print(json.load(sys.stdin)["hostId"])')" || fail "approving the link demo failed"
deadline=$((SECONDS + 90))
until curl -sf "$api/v1/hosts/$link_host" -H "Authorization: Bearer $token" | python3 -c 'import json, sys
host = json.load(sys.stdin)
sys.exit(0 if host["online"] and host["status"] == "pending" else 1)'; do
  ((SECONDS < deadline)) || fail "the link demo laptop didn't come online, pending: $(tail -3 "$out/link-3.log")"
  sleep 1
done

# Monitoring (ADR 0036): every dashboard in ops/grafana/dashboards is loaded, and the control plane's meters reach
# Prometheus (sent once a minute, so the first may take that long).
files=(ops/grafana/dashboards/*.json)
dashboards="$(curl -sf "http://localhost:3300/api/search?tag=idleo" | python3 -c 'import json, sys; print(len(json.load(sys.stdin)))')"
[[ "$dashboards" == "${#files[@]}" ]] || fail "Grafana has $dashboards of the ${#files[@]} dashboards"
deadline=$((SECONDS + 150))
until curl -sf "http://localhost:9190/api/v1/query" --data-urlencode 'query=count(jvm_memory_used_bytes{service_name="control-plane"})' |
  python3 -c 'import json, sys; sys.exit(0 if json.load(sys.stdin)["data"]["result"] else 1)'; do
  ((SECONDS < deadline)) || fail "the control plane's meters didn't reach Prometheus"
  sleep 5
done

stop_started=$SECONDS
./start.sh --stop >>"$out/start-check.log" 2>&1
deadline=$((SECONDS + 60))
while kill -0 "$start_pid" 2>/dev/null; do
  ((SECONDS < deadline)) || fail "./start.sh was still running a minute after --stop"
  sleep 1
done
trap - EXIT

leftovers=""
[[ -z "$(docker ps -q --filter label=com.docker.compose.project=idleo-local)" ]] || leftovers+=" containers"
pgrep -f "private/local/agent-[0-9].toml" >/dev/null && leftovers+=" agents"
pgrep -f "dist-website-local" >/dev/null && leftovers+=" website"
for port in 8080 9443 3000 3002 3003 3004 3300; do
  (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null && leftovers+=" port-$port"
done
[[ -z "$leftovers" ]] || fail "still running after ./start.sh --stop:$leftovers"
printf 'start-check: ./start.sh ready in %s s; a screen on each of the three development servers; session %s booked and completed; the link demo laptop approved and online, pending; --stop left nothing running (%s s): PASS\n' \
  "$ready_in" "$session" $((SECONDS - stop_started))
