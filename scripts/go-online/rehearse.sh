#!/usr/bin/env bash
# Rehearses launch day on this Mac (docs/runbooks/going-online.md, "Rehearsing it"): launch.sh's own steps, on the k3d
# cluster, with production's own folder, on the commit that's checked out. No real account, key or file of production's is
# read or written: everything it needs is made up, in a copy of the repository of its own under private/rehearsal/
# (gitignored), and stand-ins on this machine take the place of what needs an account:
#
#   GitHub, for Flux          a git server of its own, with production's folder as this commit has it
#   the server                k3d's node: k3s as the server runs it, with the server's own ingress and ports
#   R2                        MinIO, with a bucket and keys for each use
#   Let's Encrypt             a certificate authority of its own
#   production's images       this Mac's build of the same commit (production's are for another processor)
#   Grafana Cloud, Resend     Grafana and a mail catcher
#   the domain                idleo-rehearsal.test
#
#   scripts/go-online/rehearse.sh              every step, about an hour and a half, and nothing left behind
#   scripts/go-online/rehearse.sh --keep       leave the cluster and the copy up afterwards, passed or failed
#   scripts/go-online/rehearse.sh --from 4     carry on from a step of a rehearsal that was kept, on this checkout's commit
#   scripts/go-online/rehearse.sh --only 4     one step of a rehearsal that was kept
#   scripts/go-online/rehearse.sh --down       take down one that was kept
#
# It ends with a line for each step: pass, fail, or what only the real server proves, how long it took and how much came
# over the network meanwhile (the whole machine's, the cluster's images among it, so an upper bound), and to and from the
# cluster. The logs stay in private/rehearsal/logs/.
set -euo pipefail
real="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
here="$real/private/rehearsal"
copy="$here/IdleO"
served="$here/served"
logs="$here/logs"
results="$here/results.txt"
rehearsal_domain=idleo-rehearsal.test
git_port=18443
grafana_port=13000
mailbox_port=18026
minio_image=docker.io/pgsty/minio:RELEASE.2026-08-04T00-00-00Z@sha256:b6bfe7239bfc83fb90d31612d9704d86039dd714f7904b3f1ad68f211e602372
grafana_image=ghcr.io/gameboy-21/ci-images:otel-lgtm-0.39.0@sha256:4c8056c9c05fcb3c8fd93800e85334bfd79b4d0271b47a54a121a64af41fe1fe
mail_image=ghcr.io/gameboy-21/ci-images:mailpit-v1.33.0@sha256:9b3a463be15354c0f0eba91697d80e3e0d8a5623ef0e627cacc836bc17fd5231
stand_in() { printf 'idleo-rehearsal-%s' "$1"; }
tell() { printf 'rehearsal: %s\n' "$*"; }
give_up() { printf 'rehearsal: STOPPED: %s\n' "$*" >&2; exit 1; }

# production's folder as Flux is to read it: what the copy's main has, with the stand-ins the Mac's cluster needs
# (rehearsal.py). The copy's repository runs this on every push, launch.sh's own among them.
if [[ "${1:-}" == --pushed ]]; then
  unset GIT_DIR GIT_QUARANTINE_PATH
  commit="$(git -C "$here/origin.git" rev-parse main)"
  rm -rf "${served:?}/deploy"
  git -C "$here/origin.git" archive main deploy | tar -x -C "$served"
  python3 "$real/scripts/go-online/rehearsal.py" stand-ins "$served/deploy" "$(cat "$here/stand-ins.json")"
  # Production's guard wants HTTPS where the audit log's copies go, and the storage stand-in speaks plain HTTP: those
  # copies alone can't be made here, and only R2 itself proves them.
  sealed="$served/deploy/clusters/production/secrets/idleo/control-plane.yaml"
  if [[ -s "$sealed" ]]; then
    SOPS_AGE_KEY_FILE="$copy/private/age/production.agekey" sops set "$sealed" '["data"]["AUDIT_OFFSITE_ENDPOINT"]' \
      "\"$(printf 'https://%s:443' "$(jq -r .storage "$here/stand-ins.json")" | openssl base64 -A)\""
  fi
  git -C "$served" add -A
  git -C "$served" diff --cached --quiet || git -C "$served" commit -q -m "production's folder at $commit, for the rehearsal"
  exit 0
fi

keep=false
down=false
from=1
only=""
while (($#)); do
  case "$1" in
    --keep) keep=true ;;
    --down) down=true ;;
    --from) from="${2:-}"; keep=true; shift ;;
    --only) only="${2:-}"; keep=true; shift ;;
    *) sed -n '2,23p' "$0"; exit 2 ;;
  esac
  shift
done
names=(plans prepare deploy security backups settings sites alerts smoke)
[[ "${only:-$from}" =~ ^[1-9]$ ]] && ((${only:-$from} <= ${#names[@]})) || give_up "a step is 1 to ${#names[@]}"
from="${only:-$from}"
git -C "$real" check-ignore -q "$here/probe" || give_up "private/rehearsal/ isn't gitignored"
# shellcheck source=scripts/lib/toolchains.sh
root="$real" && . "$real/scripts/lib/toolchains.sh"
for tool in docker k3d kubectl helm sops age-keygen jq cargo python3; do
  command -v "$tool" >/dev/null || give_up "$tool isn't installed"
done
docker info >/dev/null 2>&1 || give_up "Docker isn't running: start Docker Desktop, then run this again"
umask 022
mkdir -p "$logs"
# A Mac that sleeps halfway leaves connections hanging, so it's kept awake until this ends.
caffeinate -is -w $$ &

take_down() {
  [[ ! -s "$here/git.pid" ]] || kill "$(cat "$here/git.pid")" 2>/dev/null || true
  local name
  for name in storage grafana mail; do docker rm -f -v "$(stand_in "$name")" >/dev/null 2>&1 || true; done
  [[ ! -x "$copy/scripts/k8s/down.sh" ]] || "$copy/scripts/k8s/down.sh" >/dev/null || true
  # Everything but the logs and the results, which hold nothing real.
  local path
  for path in "$copy" "$served" "$here/origin.git" "$here/usb" "$here/ca" "$here/curl" "$here/stand-ins.json" \
    "$here/tofu.json" "$here/git.pid" "$here/root-passphrase"; do
    rm -rf "${path:?}"
  done
}
if $down; then
  take_down
  tell "nothing of the rehearsal is left but its logs, in private/rehearsal/logs/"
  exit 0
fi

rehearsing() { [[ -s "$here/stand-ins.json" ]] && k3d cluster list idleo >/dev/null 2>&1; }
if ((from <= 2)) && [[ -z "$only" || "$only" == 2 ]]; then
  ! k3d cluster list idleo >/dev/null 2>&1 ||
    give_up "there's a k3d cluster already: scripts/go-online/rehearse.sh --down for a rehearsal's, scripts/k8s/down.sh for another"
  [[ ! -e "$copy" ]] || give_up "there's a rehearsal's copy already: scripts/go-online/rehearse.sh --down"
elif ((from > 2)); then
  rehearsing || give_up "there's no rehearsal to carry on with: start one with --keep"
fi

# --- 1. The server's plans ----------------------------------------------------------------------------------------

rehearse_plans() { "$real/scripts/go-online/tofu.sh" check; }

# --- 2. What launch day starts with -------------------------------------------------------------------------------

# The three keys made on the Mac, by the scripts that make them, each committed in the copy as the runbook says.
make_keys() {
  scripts/deploy/age-key.sh production
  mkdir -p "$here/usb"
  (umask 077 && openssl rand -hex 24 >"$here/root-passphrase")
  IDLEO_ROOT_PASSPHRASE_FILE="$here/root-passphrase" scripts/go-online/certificates.sh
  CARGO_TARGET_DIR="$real/agent/target" scripts/release/new-release-key.sh "$here/usb/idleo-release.key"
  git add .sops.yaml deploy/clusters/production/agents-root.pem agent/release-keys/release.pub
  git commit -q -m "give production its age key, its agents' root and the app's release key"
}
# The keys file, every value made up. The addresses are the rehearsal's own domain's, which nobody has.
make_keys_file() {
  local online=private/go-online
  (
    umask 077
    cat >"$online/keys.env" <<KEYS
CLOUDFLARE_ACCOUNT_ID=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
FIREBASE_API_KEY=made-up
FIREBASE_AUTH_DOMAIN=$rehearsal_domain
FIREBASE_PROJECT_ID=idleo-rehearsal
RESEND_API_KEY=made-up
RESEND_WEBHOOK_SECRET=whsec_$(openssl rand -base64 24)
GRAFANA_URL=http://127.0.0.1:$grafana_port
GRAFANA_RULES_TOKEN=
ALERTS_TO=alerts@$rehearsal_domain
GRAFANA_OTLP_ENDPOINT=https://otlp.$rehearsal_domain/otlp
GRAFANA_OTLP_AUTHORIZATION=Basic bWFkZS11cA==
GRAFANA_PROMETHEUS_URL=https://prometheus.$rehearsal_domain/api/prom/push
GRAFANA_PROMETHEUS_USER=1
GRAFANA_PROMETHEUS_TOKEN=made-up
GITHUB_STATUS_TOKEN=made-up
GRIEVANCE_NAME=Asha Rao
GRIEVANCE_EMAIL=grievance@$rehearsal_domain
GRIEVANCE_POSTAL_ADDRESS=1 Rehearsal Road, Bengaluru 560001
KEYS
    openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null |
      jq -Rs --arg email "idleo-erasure@idleo-rehearsal.iam.gserviceaccount.com" \
        '{type: "service_account", project_id: "idleo-rehearsal", private_key_id: "made-up", private_key: ., client_email: $email,
          client_id: "1", token_uri: "https://oauth2.googleapis.com/token"}' >"$online/firebase-admin.json"
  )
}
# R2's place. Its port is 443, where the pods' network rules let them go.
start_storage() {
  local user password bucket
  user=rehearsal
  password="$(openssl rand -hex 24)"
  docker run -d --name "$(stand_in storage)" --network k3d-idleo --restart unless-stopped \
    -e MINIO_ROOT_USER="$user" -e MINIO_ROOT_PASSWORD="$password" "$minio_image" server /data --address :443 >/dev/null
  storage_address="$(docker inspect "$(stand_in storage)" --format '{{(index .NetworkSettings.Networks "k3d-idleo").IPAddress}}')"
  [[ -n "$storage_address" ]] || give_up "the storage stand-in has no address"
  for bucket in sessions backups audit releases; do
    docker exec "$(stand_in storage)" mkdir -p "/data/idleo-production-$bucket"
  done
  # What tofu.sh output says, for secrets.sh.
  (umask 077 && jq -n --arg endpoint "http://$storage_address:443" --arg user "$user" --arg password "$password" '
    {access_key_id: $user, secret_access_key: $password} as $key |
    {r2: {value: {endpoint: $endpoint, agents_keys_token: "made-up",
      buckets: (["sessions", "backups", "audit", "releases"] | map({(.): "idleo-production-\(.)"}) | add),
      keys: (["sessions", "backups", "audit", "releases", "releases-read"] | map({(.): $key}) | add)}}}' >"$here/tofu.json")
}
make_authority() {
  mkdir -p "$here/ca" "$here/curl"
  (
    umask 077
    openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 7 -subj "/CN=IdleO rehearsal" \
      -addext basicConstraints=critical,CA:true -addext keyUsage=critical,keyCertSign,cRLSign \
      -keyout "$here/ca/ca.key" -out "$here/ca/ca.pem" 2>/dev/null
  )
  # The API at its own address and port, as launch.sh and the security test ask for it.
  printf 'cacert = "%s"\nconnect-to = "api.%s:443:127.0.0.1:8443"\n' "$here/ca/ca.pem" "$rehearsal_domain" >"$here/curl/.curlrc"
}
settings_file() {
  jq -n --arg domain "$rehearsal_domain" --arg storage "$storage_address" \
    --arg chart "$(cat "$copy/private/k8s/digest-chart")" --arg image "$(cat "$copy/private/k8s/digest-control-plane")" \
    '{domain: $domain, storage: $storage, chart: $chart, "control-plane": $image}' >"$here/stand-ins.json"
}
rehearse_prepare() {
  git clone -q --local "$real" "$copy"
  cd "$copy"
  git checkout -q -B main "$(git -C "$real" rev-parse HEAD)"
  git clone -q --bare "$copy" "$here/origin.git"
  git remote set-url origin "$here/origin.git"
  mkdir -p "$served"
  git init -q -b main "$served"
  mkdir -p private/go-online
  chmod 700 private/go-online

  scripts/k8s/up.sh --bare
  start_storage
  make_authority
  settings_file

  # The domain, and where Flux finds the repository: the only two lines of the copy that aren't main's.
  sed -i.bak "s/^IDLEO_DOMAIN=.*/IDLEO_DOMAIN=$rehearsal_domain/" deploy/domain.env
  sed -i.bak "s|url: https://github.com/GaMeBoY-21/IdleO$|url: http://host.k3d.internal:$git_port/served|" \
    deploy/clusters/production/flux-system/sync.yaml
  rm -f deploy/domain.env.bak deploy/clusters/production/flux-system/sync.yaml.bak
  git commit -q -a -m "the rehearsal's domain, and its own git server"
  make_keys
  make_keys_file
  printf '#!/bin/sh\nexec "%s" --pushed\n' "$real/scripts/go-online/rehearse.sh" >"$here/origin.git/hooks/post-receive"
  chmod +x "$here/origin.git/hooks/post-receive"
  git push -q origin main
  k3d kubeconfig get idleo >private/go-online/kubeconfig
  chmod 600 private/go-online/kubeconfig
}

# --- launch.sh's own steps, in the copy ---------------------------------------------------------------------------

# Every rehearsed step runs in the copy, with launch.sh's functions and these in place of what reaches a real account.
in_the_copy() {
  cd "$copy"
  export IDLEO_SERVER_EXEC="docker exec -i k3d-idleo-server-0" IDLEO_TOFU_OUTPUT="$here/tofu.json" CURL_HOME="$here/curl"
  # shellcheck source=scripts/go-online/launch.sh
  . "$copy/scripts/go-online/launch.sh" --from 1
  [[ "$root" == "$copy" && "$online" == "$copy/private/go-online" ]] || give_up "launch.sh isn't the copy's"
  open_tunnel() { :; }
  close_tunnel() { :; }
  gh() { stop "a rehearsal asks GitHub for nothing"; }
  in_tofu() {
    [[ "$*" == "output -raw server_address" ]] || stop "a rehearsal has no server of its own: tofu.sh $*"
    echo 192.0.2.10
  }
  # Nothing is reported to GitHub, so nothing may say it was.
  reported_on_github() { :; }
  say() {
    [[ "$*" != "Flux reported"* ]] || set -- "Flux's report on GitHub: only the real server"
    printf 'go-online: %s\n' "$*"
  }
}
git_server() {
  [[ -s "$here/git.pid" ]] && kill -0 "$(cat "$here/git.pid")" 2>/dev/null && return 0
  python3 "$real/scripts/go-online/rehearsal.py" serve "$here" "$git_port" >"$logs/git.log" 2>&1 </dev/null &
  echo "$!" >"$here/git.pid"
}

# --- 3. The release -----------------------------------------------------------------------------------------------

# What the real cluster doesn't need: a way for Flux to this Mac's git server and registry, and the certificates' authority.
lay_stand_ins() {
  local host
  host="$(docker exec k3d-idleo-server-0 sh -c 'getent hosts host.k3d.internal || grep host.k3d.internal /etc/hosts' | awk '{print $1; exit}')"
  [[ -n "$host" ]] || host="$(kubectl -n kube-system get configmap coredns -o jsonpath='{.data.NodeHosts}' | awk '/host.k3d.internal/ {print $1}')"
  [[ -n "$host" ]] || give_up "the cluster has no address for this machine"
  kubectl apply -f - >/dev/null <<YAML
apiVersion: v1
kind: Namespace
metadata: { name: flux-system }
---
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata: { name: rehearsal, namespace: flux-system }
spec:
  podSelector: { matchLabels: { app: source-controller } }
  policyTypes: [Egress]
  egress:
    - to: [{ ipBlock: { cidr: 172.16.0.0/12 } }]
      ports: [{ port: 5000, protocol: TCP }]
    - to: [{ ipBlock: { cidr: $host/32 } }]
      ports: [{ port: $git_port, protocol: TCP }]
---
apiVersion: v1
kind: Namespace
metadata: { name: cert-manager }
YAML
  kubectl -n cert-manager create secret tls rehearsal-ca --cert="$here/ca/ca.pem" --key="$here/ca/ca.key" \
    --dry-run=client -o yaml | kubectl apply -f - >/dev/null
}
# The agents' address shows the certificate our own authority made, over its own port.
agents_answer() {
  openssl s_client -connect 127.0.0.1:19443 -servername "agents.$rehearsal_domain" -verify_hostname "agents.$rehearsal_domain" \
    -verify_return_error -alpn h2 -CAfile "$copy/deploy/clusters/production/agents-root.pem" </dev/null 2>/dev/null |
    grep -q 'Verify return code: 0'
}
canary_phase() { kubectl -n idleo get canary idleo-control-plane -o jsonpath='{.status.phase}'; }
# A second release, as every deploy after the first is: Flagger moves the traffic to it a step at a time.
second_release() {
  local tag before deadline phase="" weight="" was=""
  tag="$(git rev-parse --short=12 HEAD)-again"
  before="$(kubectl -n idleo get canary idleo-control-plane -o jsonpath='{.status.lastPromotedSpec}')"
  docker build -q -f control-plane/Dockerfile -t "localhost:5050/idleo-control-plane:$tag" --build-arg VERSION="$tag" \
    --build-arg REVISION="$(git rev-parse HEAD)" . >"$logs/build-again.log" 2>&1 || give_up "the second release didn't build"
  docker push "localhost:5050/idleo-control-plane:$tag" 2>&1 | sed -n 's/.*digest: \(sha256:[0-9a-f]\{64\}\).*/\1/p' | tail -1 \
    >private/k8s/digest-control-plane
  storage_address="$(jq -r .storage "$here/stand-ins.json")"
  settings_file
  "$real/scripts/go-online/rehearse.sh" --pushed
  local asked
  asked="$(date +%s)"
  kubectl -n flux-system annotate --overwrite gitrepository/flux-system "reconcile.fluxcd.io/requestedAt=$asked" >/dev/null
  tell "a second release, through its canary"
  deadline=$((SECONDS + 1800))
  while true; do
    phase="$(canary_phase)"
    weight="$(kubectl -n idleo get canary idleo-control-plane -o jsonpath='{.status.canaryWeight}')"
    [[ "$phase $weight" == "$was" ]] || tell "canary: $phase, $weight % of the traffic"
    was="$phase $weight"
    [[ "$phase" != Failed ]] || give_up "the canary failed: kubectl -n idleo describe canary idleo-control-plane"
    [[ "$phase" == Succeeded && "$(kubectl -n idleo get canary idleo-control-plane -o jsonpath='{.status.lastPromotedSpec}')" != "$before" ]] && break
    ((SECONDS < deadline)) || give_up "the canary isn't done after half an hour"
    sleep 5
  done
  wait_for_release
}
rehearse_deploy() {
  in_the_copy
  git_server
  lay_stand_ins
  step_deploy
  agents_answer || give_up "the agents' address doesn't show our own authority's certificate"
  tell "the agents' address shows our own authority's certificate"
  second_release
}

# --- 4 and 5. The attacks, and the backups ------------------------------------------------------------------------

rehearse_security() { in_the_copy; git_server; step_security; }
rehearse_backups() { in_the_copy; git_server; step_backups; }

# --- 6. Production's settings, as the running release has them ----------------------------------------------------

rehearse_settings() {
  in_the_copy
  local status started codes given markets failed=0
  held() { if "${@:2}"; then tell "PASS $1"; else tell "FAIL $1"; failed=1; fi; }
  # What the running control plane has beside the chart's defaults, which are production's: names alone, never a value.
  given="$(kubectl -n idleo get deployment/idleo-control-plane-primary configmap/idleo-control-plane-primary \
    secret/idleo-control-plane-primary -o json |
    jq -r '.items[] | (.data // {} | keys[]), (.spec.template.spec.containers[]?.env[]?.name)')"
  # Whether the answer given says so; an empty one never does.
  says() { jq -e "$2" <<<"$1" >/dev/null 2>&1; }
  # The prod profile's guard refuses to start on any development setting (ProductionSettingsGuard), so one that's up and
  # ready passed it, with the AWS and pilot settings in production's own files.
  started="$(kubectl -n idleo get deployment idleo-control-plane-primary -o jsonpath='{.status.readyReplicas}/{.spec.replicas}')"
  held "production's guard let the control plane start ($started ready)" test "${started%/*}" = "${started#*/}"
  held "its profiles are prod and cluster" test \
    "$(kubectl -n idleo get configmap idleo-control-plane-primary -o jsonpath='{.data.SPRING_PROFILES_ACTIVE}')" = prod,cluster
  held "the server is AWS's" grep -qx IDLEO_SERVER_PROVIDER=aws deploy/domain.env
  held "nothing opens sign-up, a job's internet or the GPU's scrub by a setting" test \
    "$(grep -cE 'INVITE_ONLY|INTERNET|SCRUB|EGRESS' <<<"$given") $(grep -c SPRING_DATASOURCE_URL <<<"$given")" = "0 1"
  status="$(curl -sf "https://api.$rehearsal_domain/v1/public/status")"
  # Held: stopped until a provider's keys are set, which is what the console's India row and the sites say.
  # Messages start paused, until they're turned on in the console (message-reports.md).
  held "top-ups and payouts are held, messages wait to be turned on, and nothing else is paused" says "$status" \
    '(.held | sort) == ["payouts.send", "topups"] and [.paused[].flag] == ["messages"] and (.maintenance | not)'
  markets="$(curl -sf "https://api.$rehearsal_domain/v1/public/markets")"
  held "India alone is open" says "$markets" '[.countries[] | select(.renting or .hosting) | .country] == ["IN"]'
  codes="$(OPERATOR=rehearsal scripts/k8s/ops.sh create-invites --count 1 --note rehearsal)" || true
  held "an operator command makes an invite code, as launch day's list has it" grep -qE 'IDLE-[A-Z0-9]{4}-[A-Z0-9]{4}' <<<"$codes"
  python3 "$real/scripts/go-online/rehearsal.py" smoke "$copy" "$here/ca/ca.pem" || failed=1
  ((failed == 0)) || give_up "a setting isn't production's"
}

# --- 7. The sites, on production's own domain ---------------------------------------------------------------------

rehearse_sites() {
  cd "$copy"
  local domain site page
  domain="$(sed -n 's/^IDLEO_DOMAIN=//p' "$real/deploy/domain.env")"
  export IDLEO_DOMAIN="$domain" CLOUDFLARE_ACCOUNT_ID=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa FIREBASE_API_KEY=made-up \
    FIREBASE_AUTH_DOMAIN="$domain" FIREBASE_PROJECT_ID=idleo-rehearsal
  scripts/go-online/build-sites.sh
  (cd web && pnpm size)
  page="$(find web/dist-website -path '*privacy*' -name index.html | head -1)"
  [[ -n "$page" ]] || give_up "the website has no privacy notice"
  for site in "Amazon Web Services" Mumbai; do
    grep -q "$site" "$page" || give_up "the privacy notice doesn't name $site"
  done
  ! grep -rq "$rehearsal_domain" web/dist web/dist-host web/dist-admin web/dist-website || give_up "a site has the rehearsal's domain in it"
  for site in dist dist-host dist-admin; do
    grep -rqF "https://api.$domain" "web/$site" || give_up "web/$site doesn't ask https://api.$domain"
  done
  tell "the four sites are $domain's, in their budgets, and the privacy notice names Amazon Web Services and Mumbai"
}

# --- 8. The alerts ------------------------------------------------------------------------------------------------

rehearse_alerts() {
  in_the_copy
  local grafana="http://127.0.0.1:$grafana_port" login account token deadline
  docker rm -f "$(stand_in grafana)" "$(stand_in mail)" >/dev/null 2>&1 || true
  docker run -d --name "$(stand_in mail)" --network k3d-idleo -p "127.0.0.1:$mailbox_port:8025" "$mail_image" >/dev/null
  login="$(openssl rand -hex 12)"
  docker run -d --name "$(stand_in grafana)" --network k3d-idleo -p "127.0.0.1:$grafana_port:3000" --workdir /otel-lgtm/grafana \
    -e GF_SECURITY_ADMIN_PASSWORD="$login" -e GF_SMTP_ENABLED=true -e GF_SMTP_HOST="$(stand_in mail):1025" \
    -e GF_SMTP_STARTTLS_POLICY=NoStartTLS -e GF_SMTP_FROM_ADDRESS="grafana@$rehearsal_domain" \
    -e GF_PLUGINS_PREINSTALL_DISABLED=true -e GF_PATHS_PROVISIONING=/tmp/none -e GF_PATHS_DATA=/tmp/grafana \
    --entrypoint /otel-lgtm/grafana/bin/grafana "$grafana_image" server --homepath /otel-lgtm/grafana >/dev/null
  deadline=$((SECONDS + 120))
  until curl -sf "$grafana/api/health" >/dev/null; do
    ((SECONDS < deadline)) || give_up "the Grafana stand-in didn't start: docker logs $(stand_in grafana)"
    sleep 2
  done
  ask() { curl -sSf -u "admin:$login" -H 'Content-Type: application/json' "$grafana$1" -d "$2"; }
  ask /api/datasources '{"name": "grafanacloud-rehearsal-prom", "type": "prometheus", "access": "proxy", "url": "http://nowhere.invalid"}' >/dev/null
  account="$(ask /api/serviceaccounts '{"name": "alert-rules", "role": "Admin"}' | jq -r .id)"
  token="$(ask "/api/serviceaccounts/$account/tokens" '{"name": "rehearsal"}' | jq -r .key)"
  sed -i.bak "s|^GRAFANA_RULES_TOKEN=.*|GRAFANA_RULES_TOKEN=$token|" private/go-online/keys.env
  rm -f private/go-online/keys.env.bak
  step_alerts
  deadline=$((SECONDS + 60))
  until [[ "$(curl -sf "http://127.0.0.1:$mailbox_port/api/v1/messages" | jq '[.messages[] | select(.Subject | contains("IdleOTestAlert"))] | length')" -ge 1 ]]; do
    ((SECONDS < deadline)) || give_up "the test alert's email didn't come"
    sleep 2
  done
  tell "the test alert's email came"
  docker rm -f -v "$(stand_in grafana)" "$(stand_in mail)" >/dev/null
}

# --- 9. The smoke test --------------------------------------------------------------------------------------------

# Firebase is a real account, so people sign in at the development sign-in server, and the machine is this Mac's: the real
# agent and runner, its jobs in the development distribution's sandbox. The two suites need the memory the cluster uses.
rehearse_smoke() {
  cd "$copy"
  k3d cluster stop idleo >/dev/null 2>&1 || true
  docker stop "$(stand_in storage)" >/dev/null 2>&1 || true
  tell "a job end to end in the sandbox, on today's runner (scripts/e2e/real-runner.sh)"
  scripts/e2e/real-runner.sh --verbose
  tell "signing in on each site, and the people's journeys on them (scripts/e2e/agent-online.sh)"
  E2E_PARTS="hosting account privacy payments admin" scripts/e2e/agent-online.sh --verbose
}

# --- Every step, one after another --------------------------------------------------------------------------------

only_real=(
  "OpenTofu, against AWS and Cloudflare themselves, and the server setting itself up (server.yml makes one on GitHub's machine)"
  "our signed images for the server's processor starting under Kyverno's policy, and the chart's signature"
  "Let's Encrypt's certificate for the API, through Cloudflare"
  "the CIS benchmark and check-server.sh on the real node, and its firewall"
  "the audit log's copies in R2"
  "Tailscale, Firebase, Resend, Grafana Cloud, Cloudflare Pages, and Flux's report on GitHub"
)
# What has come in over this machine's way to the internet, in bytes.
received() {
  local interface
  interface="$(route -n get default 2>/dev/null | awk '/interface:/ {print $2}')"
  netstat -ibn -I "${interface:-en0}" | awk 'NR == 2 {print $7}'
}
# What has gone between this machine and the cluster, which on launch day goes over its network, through the tunnel.
tunnelled() { docker exec k3d-idleo-serverlb cat /sys/class/net/eth0/statistics/rx_bytes 2>/dev/null || echo 0; }
finish() {
  local status=$?
  if $keep; then
    tell "kept: private/rehearsal/ and the cluster (--from N carries on, --down takes it down)"
  else
    take_down
    tell "taken down"
  fi
  exit "$status"
}
trap finish EXIT
# In braces, so that bash has read all of it before a step starts: this file may change during an hour's run.
{
((from > 1)) || rm -f "$results"
failed=0
for ((number = from; number <= ${#names[@]}; number++)); do
  [[ -z "$only" || "$number" == "$only" ]] || continue
  name="${names[number - 1]}"
  printf '\n== %d of %d: %s\n' "$number" "${#names[@]}" "$name"
  began=$SECONDS before="$(received)" through="$(tunnelled)" outcome=PASS
  set +e
  (set -euo pipefail; "rehearse_$name") 2>&1 | tee "$logs/$name.log"
  status=${PIPESTATUS[0]}
  set -e
  ((status == 0)) || { outcome="FAIL (exit $status)"; failed=1; }
  now="$(tunnelled)"
  ((now >= through)) || now="$through"
  printf '%d. %-9s %-14s %2dm%02ds  %5d MB received, %3d MB to and from the cluster\n' "$number" "$name" "$outcome" \
    $(((SECONDS - began) / 60)) $(((SECONDS - began) % 60)) $((($(received) - before) / 1000000)) \
    $(((now - through) / 1000000)) | tee -a "$results"
  ((failed == 0)) || break
done
printf '\nrehearsal: the steps\n'
cat "$results"
printf '\nOnly the real server and accounts prove:\n'
printf '  - %s\n' "${only_real[@]}"
((failed == 0)) || give_up "step $number, ${names[number - 1]}, failed: private/rehearsal/logs/${names[number - 1]}.log"
exit 0
}
