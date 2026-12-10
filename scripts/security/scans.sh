#!/usr/bin/env bash
# The nightly scans of the running stack (ADR 0062), on the local stack only, never on anyone else's systems:
#
#   scripts/security/scans.sh fuzz   Schemathesis over every operation in api/openapi.yaml, signed in as a renter: no
#                                    request may make the API answer 5xx (a crash, or input it didn't expect)
#   scripts/security/scans.sh zap    ZAP's baseline (passive) scan of the app, the host site, the admin site and the
#                                    website: no alert of Medium risk or above, but the ones accepted in
#                                    scripts/security/zap-accepted.tsv, each with its finding and reason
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
  # The stack's own renter, activated and with credit (agent-online.sh --keep-running's account): access is by invite.
  token="$(stack_token nikki)"
  [[ -n "$token" ]] || fail "no token from the development sign-in server"
  # A full API key, which outlives the run (a sign-in's token lasts minutes): the calls only a browser may make answer
  # 403 to it, as they should.
  key="$(curl -sf -X POST "$api/v1/api-keys" -H "Authorization: Bearer $token" -H "Idempotency-Key: $(uuidgen)" \
    -H 'Content-Type: application/json' -d '{"name":"fuzz","scope":"full"}' | json_field key)"
  [[ -n "$key" ]] || fail "no API key for the run"
  log "Schemathesis over every operation, as a renter"
  status=0
  docker run --rm ${network[@]+"${network[@]}"} -v "$root/api:/spec:ro" -v "$out:/out" "$schemathesis" run /spec/openapi.yaml \
    --url "http://$here:8080" -H "Authorization: Bearer $key" \
    --checks not_a_server_error --max-examples 25 --request-timeout 15 --suppress-health-check filter_too_much \
    --report junit --report-dir /out >"$out/run.txt" 2>&1 || status=$?
  tail -30 "$out/run.txt"
  grep -q "Schemathesis v" "$out/run.txt" || fail "Schemathesis didn't run: $out/run.txt"
  [[ "$status" == 0 ]] || fail "the API answered 5xx to a request (exit $status): $out/run.txt"
  log "PASS: no request made the API answer 5xx"
  exit 0
fi

log "ZAP's baseline scan of the four sites"
for site in app:3000 host:3003 admin:3004 website:3002; do
  name="${site%%:*}"
  docker run --rm ${network[@]+"${network[@]}"} -v "$out:/zap/wrk:rw" "$zap" zap-baseline.py \
    -t "http://$here:${site#*:}/" -I -r "$name.html" -J "$name.json" >"$out/$name.txt" 2>&1 ||
    fail "ZAP couldn't scan $name: $out/$name.txt"
done
python3 - "$out" "$root/scripts/security/zap-accepted.tsv" <<'PY'
import json, sys
out, accepted_file = sys.argv[1], sys.argv[2]
accepted = {}
for line in open(accepted_file):
    if line.strip() and not line.startswith("#"):
        plugin, name, reason = line.rstrip("\n").split("\t")
        accepted[(plugin, name)] = reason
found = []
for site in ("app", "host", "admin", "website"):
    for target in json.load(open(f"{out}/{site}.json"))["site"]:
        for alert in target["alerts"]:
            if int(alert["riskcode"]) >= 2 and (alert["pluginid"], alert["name"]) not in accepted:
                found.append(f'{site}: {alert["pluginid"]} {alert["name"]} ({alert["riskdesc"]})')
if found:
    sys.exit("scans: FAIL: alerts of Medium risk or above:\n  " + "\n  ".join(sorted(set(found))))
print("scans: PASS: no alert of Medium risk or above but the accepted ones")
PY
