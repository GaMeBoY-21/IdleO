#!/usr/bin/env bash
# The nightly scans of the running stack (ADR 0062), on the local stack only, never on anyone else's systems:
#
#   scripts/security/scans.sh fuzz   Schemathesis over every operation in api/openapi.yaml: no request may make the API
#                                    answer 5xx (a crash, or input it didn't expect). As a renter in India over all of
#                                    it, then over /v1 as one in Japan, opened on this stack (yen have no decimals), and
#                                    one in the US, which is closed (ADR 0066), then over /admin/v1 as an Owner
#   scripts/security/scans.sh zap    ZAP's baseline (passive) scan of the app, the host site, the admin site and the
#                                    website: no alert of Medium risk or above, but the ones accepted in
#                                    scripts/security/zap-accepted.tsv, each with its pages, finding and reason
#
# It starts the stack (scripts/e2e/agent-online.sh --keep-running) unless one answers already, scans, and stops what
# it started. Reports go to private/security/scans/ (the workflow uploads them). Both tools are pinned by digest.
set -euo pipefail
log() { printf 'scans: %s\n' "$*"; }
fail() { printf 'scans: FAIL: %s\n' "$*" >&2; exit 1; }
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
mode="${1:-}"
[[ "$mode" == fuzz || "$mode" == zap ]] || { echo "usage: $0 fuzz|zap" >&2; exit 2; }

schemathesis=ghcr.io/gameboy-21/ci-images:schemathesis-4.4.4@sha256:c7296e1b2f6f4877ede9014328d4f8331fd8200499047786a9cba29a9a44015d
zap=ghcr.io/zaproxy/zaproxy:2.16.1@sha256:7840969c7c9fead565bf9734b12f49f6886db90b1d35b1f74d79710bbd081dab
out="$root/private/security/scans/$mode"
rm -rf "$out" && mkdir -p "$out" && chmod a+rwx "$out"

# The stack's addresses (scripts/e2e/agent-online.sh's defaults), as a container on this machine reaches them.
if [[ "$(uname)" == Linux ]]; then network=(--network host); here=localhost; else network=(); here=host.docker.internal; fi
api=http://localhost:8080
sign_in=http://localhost:8099/idleo-local

stack_pid=""
stop_stack() {
  if [[ -n "$stack_pid" ]]; then
    kill -TERM "$stack_pid" 2>/dev/null || true
    wait "$stack_pid" 2>/dev/null || true
  fi
}
trap stop_stack EXIT
# One stack at a time: a second one's teardown would take the first one's containers with it (they share compose's
# project). Anything on the API's port is taken for a stack, and must be a whole one.
if (exec 3<>/dev/tcp/127.0.0.1/8080) 2>/dev/null; then
  curl -sf "http://localhost:3002/" >/dev/null 2>&1 ||
    fail "something holds port 8080 but the stack's website isn't answering: stop it, or let this start one"
else
  log "starting the stack (logs: $out/stack.log)"
  scripts/e2e/agent-online.sh --keep-running >"$out/stack.log" 2>&1 &
  stack_pid=$!
  for _ in $(seq 1 360); do
    curl -sf "http://localhost:3002/" >/dev/null 2>&1 && grep -q "Open http" "$out/stack.log" && break
    kill -0 "$stack_pid" 2>/dev/null || { tail -40 "$out/stack.log" >&2; fail "the stack stopped before it was ready"; }
    sleep 5
  done
  grep -q "Open http" "$out/stack.log" || fail "the stack wasn't ready in 30 minutes"
fi

if [[ "$mode" == fuzz ]]; then
  . scripts/lib/stack.sh
  compose_project=idleo-e2e operator_name=scans sign_in_port=8099
  sql() {
    COMPOSE_PROJECT_NAME="$compose_project" docker compose -f control-plane/compose.yaml exec -T postgres \
      psql -U controlplane -d controlplane -v ON_ERROR_STOP=1 -qtA -c "$1"
  }
  # A full API key, which outlives the run (a sign-in's token lasts minutes): the calls only a browser may make answer
  # 403 to it, as they should.
  key_of() {
    curl -sf -X POST "$api/v1/api-keys" -H "Authorization: Bearer $1" -H "Idempotency-Key: $(uuidgen)" \
      -H 'Content-Type: application/json' -d '{"name":"fuzz","scope":"full"}' | json_field key
  }
  # An event stream's answer never ends, so a fuzzer reading it whole can only time out: every run leaves them out.
  streams='/(events|stream)$'
  # Every operation whose path matches $2 and not $3 (Schemathesis keeps only the last of a repeated filter, so one
  # pattern), with the headers after it; $1 names the run and its report.
  failed=()
  fuzz() {
    local name="$1" paths="$2" excluded="$3" status=0
    shift 3
    log "Schemathesis over $paths, as $name"
    docker run --rm ${network[@]+"${network[@]}"} -v "$root/api:/spec:ro" -v "$out:/out" "$schemathesis" run /spec/openapi.yaml \
      --url "http://$here:8080" --include-path-regex "$paths" --exclude-path-regex "$excluded" "$@" \
      --checks not_a_server_error --max-examples 25 --request-timeout 15 --suppress-health-check filter_too_much \
      --report junit --report-junit-path "/out/$name.xml" >"$out/$name.txt" 2>&1 || status=$?
    tail -30 "$out/$name.txt"
    grep -q "Schemathesis v" "$out/$name.txt" || fail "Schemathesis didn't run: $out/$name.txt"
    # Each run has its say before any fails the scan.
    # A request with no answer in time fails it too, but isn't a 5xx: say which it was.
    local what="no answer in time to some requests"
    grep -q -- "- Server error" "$out/$name.txt" && what="answered 5xx"
    [[ "$status" == 0 ]] || failed+=("$name: $what (exit $status): $out/$name.txt")
  }

  # Messages start paused, and a paused switch answers 503 (ADR 0056): this stack's database turns them on, so what
  # they do is fuzzed, as agent-online.sh's messages journey does. Each instance reads the flags again within
  # flags.refresh-every, and the public status lists what it has paused.
  sql "update flags.flags set paused = false, until = null, resume_automatically = false,
       reason = 'Fuzzing the local stack', changed_at = now() where key = 'messages'" >/dev/null
  deadline=$((SECONDS + 90))
  while curl -sf "$api/v1/public/status" | grep -q '"flag":"messages"'; do
    ((SECONDS < deadline)) || fail "the control plane still had messages paused 90 s after they were turned on"
    sleep 3
  done

  # The stack's own renter, activated and with credit (agent-online.sh --keep-running's account): access is by invite.
  token="$(stack_token nikki)"
  [[ -n "$token" ]] || fail "no token from the development sign-in server"
  key="$(key_of "$token")"
  [[ -n "$key" ]] || fail "no API key for the run"
  fuzz india '^/' "$streams" -H "Authorization: Bearer $key"

  run="fuzz-$(date +%s)"
  ops create-invites --count 3 --note "'fuzz'" --expires 1d || fail "create-invites failed: $out/ops.log"
  codes=($(grep -o 'IDLE-[A-Z0-9]\{4\}-[A-Z0-9]\{4\}' "$out/ops.log" | tail -n 3))
  ((${#codes[@]} == 3)) || fail "create-invites didn't print 3 codes: $out/ops.log"
  activate() {
    curl -sf -o /dev/null -X POST "$api/v1/me/activate" -H "Authorization: Bearer $1" -H 'Content-Type: application/json' \
      -d "{\"code\":\"$2\"}" || fail "an account couldn't be activated with its invite code"
  }
  # Someone in country $2, active and signed up while it was open; prints their key.
  key_in() {
    local person
    person="$(stack_token "$1")"
    activate "$person" "$3"
    curl -sf -o /dev/null -X PUT "$api/v1/me/region" -H "Authorization: Bearer $person" -H 'Content-Type: application/json' \
      -d "{\"country\":\"$2\"}" || fail "an account couldn't be moved to $2"
    key_of "$person"
  }
  # This stack's database alone, on India's draft texts: a real country opens in the console, with two admins.
  sql "update markets.markets set renting = true, hosting = true, legal_texts = 'in' where country in ('JP', 'US')"
  japan="$(key_in "$run-jp" JP "${codes[0]}")"
  states="$(key_in "$run-us" US "${codes[1]}")"
  sql "update markets.markets set renting = false, hosting = false where country = 'US'"
  [[ -n "$japan" && -n "$states" ]] || fail "no API key for a renter outside India"
  # Japan's payments are Stripe's, which this stack hasn't, so creating a top-up there is the catalog's 503
  # payments-unavailable before any yen amount is read; only this database edit opens Japan without it.
  fuzz japan '^/v1/' "$streams" --exclude-operation-id topUpCreate -H "Authorization: Bearer $japan"
  fuzz closed-country '^/v1/' "$streams" -H "Authorization: Bearer $states"

  # Last, since an Owner can stop the rest. Its own session and second factor are left alone, or it would sign itself out.
  token="$(stack_token "$run-admin")"
  activate "$token" "${codes[2]}"
  ops grant-admin "$run-admin@example.com" --reason "'Fuzzing the local stack'" --role owner || fail "grant-admin failed: $out/ops.log"
  session="$(python3 scripts/e2e/admin-session.py "$api" "$token")" || fail "no admin session for the run"
  fuzz owner '^/admin/v1/' "^/admin/v1/(session|second-factor)(/|\$)|$streams" \
    -H "Authorization: Bearer $token" -H "Admin-Session: $session"

  if ((${#failed[@]})); then
    printf 'scans: FAIL: %s\n' "${failed[@]}" >&2
    exit 1
  fi
  log "PASS: no request made the API answer 5xx"
  exit 0
fi

log "ZAP's baseline scan of the four sites"
for site in app:3000 host:3003 admin:3004 website:3002; do
  name="${site%%:*}"
  scan() {
    docker run --rm ${network[@]+"${network[@]}"} -v "$out:/zap/wrk:rw" "$zap" zap-baseline.py \
      -t "http://$here:${site#*:}/" -I -r "$name.html" -J "$name.json" >"$out/$name.txt" 2>&1
  }
  # ZAP now and then stops as it starts, with no report: it gets one more go. What a scan finds is judged below, once.
  scan || { log "ZAP stopped before it scanned $name; once more"; scan; } ||
    fail "ZAP couldn't scan $name: $out/$name.txt"
done
python3 - "$out" "$root/scripts/security/zap-accepted.tsv" <<'PY'
import json, sys, urllib.parse
out, accepted_file = sys.argv[1], sys.argv[2]
accepted = {}
for line in open(accepted_file):
    if line.strip() and not line.startswith("#"):
        plugin, name, pages, reason = line.rstrip("\n").split("\t")
        accepted[(plugin, name)] = set(pages.split(","))
# An alert passes only if it's accepted on every page ZAP found it on.
def is_accepted(site, alert):
    pages = accepted.get((alert["pluginid"], alert["name"]), set())
    if "*" in pages:
        return True
    on = alert.get("instances") or []
    return len(on) == int(alert["count"]) > 0 and all(f'{site}:{urllib.parse.urlsplit(i["uri"]).path}' in pages for i in on)
found = []
for site in ("app", "host", "admin", "website"):
    for target in json.load(open(f"{out}/{site}.json"))["site"]:
        for alert in target["alerts"]:
            if int(alert["riskcode"]) >= 2 and not is_accepted(site, alert):
                where = ", ".join(sorted({urllib.parse.urlsplit(i["uri"]).path for i in alert.get("instances") or []}))
                found.append(f'{site}: {alert["pluginid"]} {alert["name"]} ({alert["riskdesc"]}) on {where}')
if found:
    sys.exit("scans: FAIL: alerts of Medium risk or above:\n  " + "\n  ".join(sorted(set(found))))
print("scans: PASS: no alert of Medium risk or above but the accepted ones")
PY
