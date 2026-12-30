#!/usr/bin/env bash
# Times the whole path from choosing files to the job starting (ADR 0104): the local stack, the real agent and runner in
# the development distribution (scripts/dev-distro.sh), and a file of random bytes uploaded to object storage through a
# slow line and copied to the laptop through it.
#
#   scripts/e2e/timed-upload.sh [--whole] [--size-mb 1400] [--mbps 10]
#
# The line: the renter's upload and the laptop's download each go no faster than --mbps (scripts/e2e/slow-proxy.py in
# front of object storage). 1.4 GB at 10 Mb/s takes as long as 14 GB at 100 Mb/s. --whole sends each file as one, as
# before pieces, and rents once the upload is ready: the number to compare with.
#
# It prints a timeline: the upload started, renting opened, booked, first and last piece on the laptop, the last piece in
# storage and the job started. The job's image is on the laptop before the clock starts, as the app keeps it.
# Needs Docker and the development distribution image (built here if missing). It has its own ports, compose project
# and distribution; LOCAL_REGISTRY_PORT moves its registry. Everything it writes is under private/timed-upload/.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$(pwd)"
whole=""
size_mb=1400
mbps=10
while (($# > 0)); do
  case "$1" in
    --whole) whole="--whole" ;;
    --size-mb) size_mb="${2:?}"; shift ;;
    --mbps) mbps="${2:?}"; shift ;;
    *) echo "timed-upload: unknown option $1" >&2; exit 2 ;;
  esac
  shift
done

out="$root/private/timed-upload"
http_port="${E2E_HTTP_PORT:-8181}"
grpc_port="${E2E_GRPC_PORT:-9544}"
sign_in_port="${LOCAL_SIGN_IN_PORT:-8198}"
storage_port="${LOCAL_STORAGE_PORT:-9201}"
proxy_port="${TIMED_PROXY_PORT:-9301}"
mail_smtp_port="${LOCAL_MAIL_SMTP_PORT:-1126}"
mail_web_port="${LOCAL_MAIL_WEB_PORT:-8126}"
export LOCAL_REGISTRY_PORT="${LOCAL_REGISTRY_PORT:-5002}"
export IDLEO_DEV_DISTRO="${IDLEO_DEV_DISTRO:-idleo-timed-distro}"
web_port=3101
compose_project=idleo-timed
operator_name=timed-upload-script
log() { printf 'timed-upload: %s\n' "$*"; }
fail() { printf 'timed-upload: FAIL: %s\n' "$*" >&2; exit 1; }
# shellcheck source=scripts/lib/stack.sh
. "$root/scripts/lib/stack.sh"

git check-ignore -q "$out/probe" || fail "private/timed-upload/ isn't gitignored"
control_plane_pid=""
proxy_pid=""
cleanup() {
  local status=$?
  set +e
  [[ -f "$out/agent-1.pid" ]] && kill -TERM "$(cat "$out/agent-1.pid")" 2>/dev/null
  [[ -n "$proxy_pid" ]] && kill -TERM "$proxy_pid" 2>/dev/null
  if [[ -n "$control_plane_pid" ]] && kill -0 "$control_plane_pid" 2>/dev/null; then
    kill -TERM -- "-$control_plane_pid" 2>/dev/null
    for _ in $(seq 1 60); do kill -0 "$control_plane_pid" 2>/dev/null || break; sleep 0.5; done
    kill -KILL -- "-$control_plane_pid" 2>/dev/null
    wait "$control_plane_pid" 2>/dev/null
  fi
  scripts/dev-distro.sh down >>"$out/distro.log" 2>&1
  COMPOSE_PROJECT_NAME="$compose_project" docker compose -f control-plane/compose.yaml down --volumes --remove-orphans >>"$out/compose.log" 2>&1
  rm -rf "$out/work"
  exit "$status"
}
mkdir -p "$out"
rm -f "${out:?}"/{agent-build,agent-1,compose,control-plane,dev-ca,distro,distro-build,job-image,ops,proxy,warm-up}.log "${out:?}"/*.pid "${out:?}"/agent-1.toml
rm -r -f "${out:?}/agent-1" "${out:?}/work"
trap cleanup EXIT
trap 'exit 130' INT TERM

docker info >/dev/null 2>&1 || fail "Docker isn't running"
for port in "$http_port" "$grpc_port" "$sign_in_port" "$storage_port" "$proxy_port" "$mail_smtp_port" "$mail_web_port"; do
  ! port_in_use "$port" || fail "port $port is already in use"
done
[[ -z "$(docker ps -q --filter "publish=$LOCAL_REGISTRY_PORT")" ]] ||
  fail "a container already publishes port $LOCAL_REGISTRY_PORT (set LOCAL_REGISTRY_PORT)"

control-plane/scripts/dev-ca.sh >>"$out/dev-ca.log" 2>&1
docker image inspect "idleo-distro-dev:$(tr -d '[:space:]' <agent/distro/VERSION)" >/dev/null 2>&1 || {
  log "building the development distribution, once"
  scripts/build-distro.sh --dev >"$out/distro-build.log" 2>&1 || fail "the distribution didn't build; see $logs_dir/distro-build.log"
}

stack_control_plane_settings() {
  export IDENTITY_INVITE_ONLY=false
  export LIMITS_REQUESTS_PER_MINUTE=100000 LIMITS_LOG_READS_PER_MINUTE=100000
  export SESSIONS_TEMPLATES_CATALOG="file:$root/private/local/development-real.yaml"
  # Every byte to and from storage goes through the slow line: links and grants carry this address.
  export SESSIONS_STORAGE_ENDPOINT="http://localhost:$proxy_port"
}
python3 scripts/e2e/slow-proxy.py "$proxy_port" "127.0.0.1:$storage_port" --down-mbps "$mbps" --up-mbps "$mbps" \
  >"$out/proxy.log" 2>&1 &
proxy_pid=$!
stack_compose_up >>"$out/compose.log" 2>&1 || fail "compose.yaml's services didn't start; see $logs_dir/compose.log"
log "building and publishing the job image"
scripts/images/publish.sh --dev >"$out/job-image.log" 2>&1 || fail "the job image didn't publish; see $logs_dir/job-image.log"
scripts/dev-distro.sh up --registry "host.docker.internal:$LOCAL_REGISTRY_PORT" >>"$out/distro.log" 2>&1 ||
  fail "the distribution didn't start; see $logs_dir/distro.log"
scripts/dev-distro.sh refresh-runner >>"$out/distro.log" 2>&1 || fail "the runner couldn't be refreshed; see $logs_dir/distro.log"
log "starting the control plane ($logs_dir/control-plane.log)"
stack_start_control_plane
stack_build_agent
stack_await_control_plane 900
stack_await_sign_in

user="timed-$(perl -e 'printf "%08x", int(rand(2**32))')"
token="$(stack_token "$user")"
owner_token="$(stack_token "$user-owner")"
[[ -n "$token" && -n "$owner_token" ]] || fail "no token from the development sign-in server"
me="$(curl -sf "$api/v1/me" -H "Authorization: Bearer $token" | json_get .id)"
ops grant-credits --user "$me" --paise 50000 --reason "'Timed upload test credit'" --key "timed-$me" ||
  fail "grant-credits failed; see $logs_dir/ops.log"

host="$(stack_register_host "$owner_token" "Timed upload laptop" "$user-host")"
stack_agent_config 1
stack_enrol_agent 1 "$(stack_enrolment_code "$owner_token" "$host")"
curl -sf -X PUT "$api/v1/hosts/$host/listing" -H "Authorization: Bearer $owner_token" -H 'Content-Type: application/json' \
  -d '{"batchPricePaisePerMin": 2, "gpuTempCapC": 85, "keepFreeGb": 10}' >/dev/null || fail "PUT listing failed"
stack_runner="--container-runner docker:$IDLEO_DEV_DISTRO"
stack_run_agent 1 --fake-free-disk-mb 200000 --fake-gpu-vram-mb 12282
deadline=$((SECONDS + 90))
until curl -sf "$api/v1/hosts/$host" -H "Authorization: Bearer $owner_token" | grep -q '"online":true'; do
  agent_running 1 || fail "the agent exited; see $logs_dir/agent-1.log"
  ((SECONDS < deadline)) || fail "the host didn't come online"
  sleep 0.5
done
ops activate-host --host "$host" --reason "'Timed upload test host'" || fail "activate-host failed"
key="$(curl -sf -X POST "$api/v1/api-keys" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: \"$user-key\"" -d '{"name": "timed-upload", "scope": "full"}' | json_get .key)" ||
  fail "making an API key failed"
export IDLEO_API_URL="$api" IDLEO_API_KEY="$key" IDLEO_CONFIG_DIR="$out/work/config" IDLEO_NO_KEYCHAIN=1
renter() { uv run --quiet --project sdk/python python scripts/e2e/timed-upload.py "$@"; }

log "warming up: the job's image is on the laptop before the clock starts"
renter "$out/work/warm" --size-mb 1 >"$out/warm-up.log" 2>&1 || fail "the warm-up job failed; see $logs_dir/warm-up.log"

how="in pieces"
[[ -z "$whole" ]] || how="as one file, as before pieces"
log "timing: $size_mb MB $how, $mbps Mb/s each way"
renter "$out/work/timed" --size-mb "$size_mb" $whole 2>&1 | tee "$out/timeline.log"
name=pieces
[[ -z "$whole" ]] || name=whole
cp "$out/timeline.log" "$out/timeline-$name.log"
log "the line carried: $(tail -1 "$out/proxy.log")"
