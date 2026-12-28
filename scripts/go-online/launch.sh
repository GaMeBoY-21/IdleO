#!/usr/bin/env bash
# Puts production online (ADR 0069, docs/runbooks/going-online.md): run it once preflight.sh says ready. It does each step
# in order, stops at the first that fails and says what to do, and ends with what's left to do by hand. Every step can
# run again: what's already done is left as it is.
#
#   scripts/go-online/launch.sh              every step, about two hours
#   scripts/go-online/launch.sh --closed     the same, with every country closed: India's legal texts can wait, and two
#                                            admins open it in the console once they're final (docs/runbooks/markets.md)
#   scripts/go-online/launch.sh --from 4     from a step, after fixing what stopped it
#   scripts/go-online/launch.sh --dry-run    what each step would do; it needs no account and changes nothing, and brings
#                                            the 340 MB of tools a launch runs, so run it before launch day
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"
dry_run=false
closed=false
from=1
while (($#)); do
  case "$1" in
    --dry-run) dry_run=true ;;
    --closed) closed=true ;;
    --from) from="${2:-}"; shift ;;
    *) sed -n '2,12p' "$0"; exit 2 ;;
  esac
  shift
done
# rehearse.sh reads this file for its steps and calls them itself, on the Mac's cluster: nothing is launched then.
rehearsed=false
[[ "${BASH_SOURCE[0]}" == "$0" ]] || rehearsed=true
# What a rehearsal on this Mac sets, to stand in for the server, never for the real one: with any of them, nothing here
# would be proven on it.
if ! $dry_run && ! $rehearsed; then
  for rehearsal in IDLEO_SERVER_EXEC IDLEO_ONLINE CURL_HOME; do
    [[ -z "${!rehearsal:-}" ]] || stop "$rehearsal is set, which only a rehearsal does: unset it, since this is the real server"
  done
fi
steps=(preflight server deploy security backups sites alerts smoke)
[[ "$from" =~ ^[0-9]+$ ]] && ((from >= 1 && from <= ${#steps[@]})) || stop "--from takes a step, 1 to ${#steps[@]}"
name="$(domain)"
provider="$(provider)"
case "$provider" in
  aws) server_at="an EC2 instance at AWS in Mumbai" firewall_at="AWS (EC2 → Security Groups → $server_name)" ;;
  digitalocean) server_at="a droplet at DigitalOcean in Bangalore" firewall_at="DigitalOcean (Networking → Firewalls → $server_name)" ;;
esac
repository=GaMeBoY-21/IdleO
export KUBECONFIG="$server_kubeconfig" IDLEO_CLUSTER=production
will() { printf '    - %s\n' "$*"; }
# Waits up to $2 seconds for the rest to succeed; $1 is what it's waiting for.
wait_until() {
  local what="$1" deadline=$((SECONDS + $2))
  shift 2
  until "$@" >/dev/null 2>&1; do
    ((SECONDS < deadline)) || stop "$what: not yet, after waiting"
    sleep 10
    keep_tunnel
  done
}
in_tofu() { "$root/scripts/go-online/tofu.sh" "$@"; }

# --- 1. Everything it needs ---------------------------------------------------------------------------------------

step_preflight() {
  will "check every account, key and tool (scripts/go-online/preflight.sh$($closed && echo ' --closed')), and stop if any is missing"
  if $dry_run; then return; fi
  if $closed; then
    scripts/go-online/preflight.sh --closed || stop "preflight isn't ready: do what it says first"
  else
    scripts/go-online/preflight.sh || stop "preflight isn't ready: do what it says first"
  fi
}

# --- 2. The server ------------------------------------------------------------------------------------------------

# Applies infra/, unless it would delete or replace something, which is only ever done by hand.
apply_infrastructure() {
  in_tofu plan -input=false -no-color -out=/state/launch.plan "$@" >"$online/tofu/plan.log" 2>&1 ||
    { tail -30 "$online/tofu/plan.log" >&2; stop "OpenTofu couldn't plan; the whole of it is in private/go-online/tofu/plan.log"; }
  local losing
  losing="$(in_tofu show -json /state/launch.plan |
    jq -r '.resource_changes[]? | select(.change.actions | index("delete")) | .address')"
  [[ -z "$losing" ]] || stop "this would delete or replace: $(paste -sd' ' - <<<"$losing"). Read private/go-online/tofu/plan.log; if it's meant, run scripts/go-online/tofu.sh apply yourself"
  grep -E '^(Plan:|No changes)' "$online/tofu/plan.log" || true
  in_tofu apply -input=false -no-color /state/launch.plan >"$online/tofu/apply.log" 2>&1 ||
    { tail -30 "$online/tofu/apply.log" >&2; stop "OpenTofu stopped partway; running launch.sh again carries on from there"; }
}
# Changing the provider is a move to another machine, done by hand (the runbook): with the other's server still in
# OpenTofu's state, going on would leave production's data on one and its name on the other.
refuse_a_switch() {
  [[ -s "$online/tofu/production.tfstate" ]] || return 0
  local theirs other
  case "$provider" in
    aws) theirs=digitalocean_droplet other=DigitalOcean ;;
    digitalocean) theirs=aws_instance other=AWS ;;
  esac
  local held
  held="$(in_tofu state list)" || stop "OpenTofu's state couldn't be read"
  ! grep -q "^$theirs\\.production" <<<"$held" ||
    stop "production's server is at $other, and deploy/domain.env now says $provider. That's a move, not a setting to change back and forth: docs/runbooks/going-online.md, \"Moving to the other provider\""
}
# AWS's serial console, the way in when the network is gone, asks for a password, and AWS has no button that makes one.
# SSH never takes it (infra/server/sshd.conf), and the console itself stays off (infra/aws.tf).
give_the_console_a_password() {
  [[ "$provider" == aws ]] || return 0
  local password
  password="$(made SERVER_CONSOLE_PASSWORD openssl rand -hex 12)" || stop "the console's password couldn't be made"
  printf 'root:%s\n' "$password" | on_server chpasswd || stop "the server didn't take its console's password"
}
reach_publicly() { ssh "${ssh_options[@]}" "root@$public_address" "$@"; }
reach_privately() { [[ -n "$(server_private_address)" ]] && on_server true; }
shut_the_door() {
  trap - EXIT
  say "closing SSH to the internet again"
  apply_infrastructure -var 'setup_from=[]'
}
# The first time there's no private way in yet, so SSH is opened to this machine's own address, and closed again whatever
# happens.
first_way_in() {
  # As two places see it: a phone's network may show a different address to each.
  local seen here
  seen="$({ curl -4 -sf -m 20 https://cloudflare.com/cdn-cgi/trace | sed -n 's/^ip=//p'; curl -4 -sf -m 20 https://checkip.amazonaws.com; } |
    grep -E '^[0-9]{1,3}(\.[0-9]{1,3}){3}$' | sort -u)" || true
  [[ -n "$seen" ]] || stop "this machine's own internet address couldn't be read"
  here="$(jq -Rnc '[inputs | . + "/32"]' <<<"$seen")"
  trap shut_the_door EXIT
  say "making the server; SSH is open to this machine's address alone until it's on the private network"
  apply_infrastructure -var "setup_from=$here"
  public_address="$(in_tofu output -raw server_address)"
  wait_until "SSH to the new server" 300 reach_publicly true
  say "the server is setting itself up (about five minutes)"
  wait_until "the server setting itself up (ssh in and read /var/log/cloud-init-output.log)" 900 \
    reach_publicly test -e /etc/idleo/set-up-finished
  # The key goes over SSH, into memory, and is gone once used.
  key TAILSCALE_AUTH_KEY | reach_publicly "umask 077; cat >/run/idleo-tailscale-key; tailscale up --auth-key=file:/run/idleo-tailscale-key --hostname=$server_name; done=\$?; rm -f /run/idleo-tailscale-key; exit \$done" ||
    stop "the server couldn't join the private network: is TAILSCALE_AUTH_KEY used up or expired? Make a new one"
  wait_until "the server on the private network" 120 reach_privately
  shut_the_door
}
step_server() {
  will "make what infra/ says: $server_at, its firewall, the DNS, Cloudflare's rules, Pages' projects and R2's buckets"
  will "wait for the server to set itself up with k3s, hardened, and put it on the private network"
  will "check it (scripts/go-online/check-server.sh), then the k3s CIS benchmark (scripts/k8s/kube-bench.sh)"
  will "check from here that only what should be open is"
  if $dry_run; then in_tofu check; return; fi
  mkdir -p "$online/tofu"
  refuse_a_switch
  if reach_privately; then
    apply_infrastructure -var 'setup_from=[]'
  else
    first_way_in
  fi
  give_the_console_a_password
  public_address="$(in_tofu output -raw server_address)"
  on_server bash -s <scripts/go-online/check-server.sh || stop "the server isn't as it should be: each FAIL above says what"
  (umask 077 && on_server cat /etc/rancher/k3s/k3s.yaml | sed "s|https://127.0.0.1:6443|https://127.0.0.1:$tunnel_port|" >"$server_kubeconfig")
  open_tunnel
  scripts/k8s/kube-bench.sh || stop "the CIS benchmark found something new (private/k8s/logs/kube-bench.txt)"
  local port
  for port in 22 80 443 6443 10250; do
    ! nc -z -w 5 "$public_address" "$port" 2>/dev/null ||
      stop "port $port of the server is open to the internet: look at its firewall at $firewall_at, and at infra/firewall.tf"
  done
  say "only Cloudflare and the agents can reach the server"
}

# --- 3. The release -----------------------------------------------------------------------------------------------

flux() { kubectl -n flux-system "$@"; }
# What Flux is doing, a line a Kustomization; nothing once each is Ready at the newest commit it has read.
flux_waiting() {
  local revision
  revision="$(flux get gitrepository flux-system -o jsonpath='{.status.artifact.revision}')"
  flux get kustomizations -o json | jq -r --arg revision "$revision" '
    (["flux-system", "infrastructure", "policies", "idleo"] - [.items[].metadata.name] | .[] | "\(.): not there yet"),
    (.items[] | (.status.conditions // [] | map(select(.type == "Ready")) | first) as $ready |
      select($ready.status != "True" or .status.lastAppliedRevision != $revision) |
      "\(.metadata.name): \($ready.message // "starting")")'
}
# Flagger runs the release on copies of its settings and Secrets, taken as it's first put in, and takes them again only for
# a release after one that worked. So a first release that couldn't start for a wrong key would never see it put right: until
# one has worked, nothing is served yet, and Flagger makes its copies anew.
take_corrected_settings() {
  local kind settings copied
  [[ "$(kubectl -n idleo get canary idleo-control-plane -o jsonpath='{.status.phase}')" == Initializing ]] || return 0
  for kind in secret configmap; do
    settings="$(kubectl -n idleo get "$kind" idleo-control-plane -o json | jq -S .data)" || return 0
    copied="$(kubectl -n idleo get "$kind" idleo-control-plane-primary -o json | jq -S .data)" || return 0
    [[ "$settings" != "$copied" ]] || continue
    kubectl -n idleo delete deployment idleo-control-plane-primary --ignore-not-found
    kubectl -n idleo delete secret,configmap idleo-control-plane-primary --ignore-not-found
    # The release's own pods read them as they start.
    kubectl -n idleo rollout restart deployment/idleo-control-plane
    say "the release starts again on its corrected settings"
    return 0
  done
}
wait_for_release() {
  local deadline=$((SECONDS + 3600)) waiting="" before=""
  while true; do
    waiting="$(flux_waiting 2>/dev/null || echo "the cluster isn't answering")"
    [[ -n "$waiting" ]] || break
    [[ "$waiting" == "$before" ]] || printf '%s\n' "$waiting" | cut -c1-160
    before="$waiting"
    ((SECONDS < deadline)) || stop "the release isn't up after an hour; docs/runbooks/deploying.md, \"A failed canary\", says where to look"
    sleep 15
    keep_tunnel
    take_corrected_settings 2>/dev/null | grep '^go-online' || true
  done
  local pinned running
  pinned="$(sed -n 's/^ *control-plane: \(sha256:[0-9a-f]*\)$/\1/p' deploy/clusters/production/idleo/release.yaml)"
  running="$(kubectl -n idleo get deployment idleo-control-plane-primary -o jsonpath='{.spec.template.spec.containers[0].image}')"
  say "production runs ${running##*/} (this checkout pins ${pinned:0:19}…)"
}
# Whether Flux's status for the idleo Kustomization on commit $1 says it succeeded (notifications.yaml).
reported_on_github() {
  [[ "$(gh api "repos/$repository/commits/$1/statuses" \
    --jq '[.[] | select(.context | startswith("kustomization/idleo/"))][0].state')" == success ]]
}
step_deploy() {
  will "write deploy/clusters/production/server.env, with every country $($closed && echo closed || echo 'as the migrations open them (India)') when the database is made, and the encrypted Secrets (scripts/go-online/secrets.sh)"
  will "commit them and push to main, after scripts/check-changed.sh --fast"
  will "give the cluster its age key, start Flux on it, and wait for the pinned release and its canary"
  will "wait for Flux to report the release on its commit on GitHub"
  will "wait for the API's certificate, and for the API to answer at https://api.$name"
  if $dry_run; then kubectl kustomize --load-restrictor LoadRestrictionsNone deploy/clusters/production >/dev/null; return; fi
  open_tunnel
  local address
  address="$(in_tofu output -raw server_address)"
  sed -i.bak -e "s/^IDLEO_SERVER_ADDRESS=.*/IDLEO_SERVER_ADDRESS=$address/" \
    -e "s/^IDLEO_MARKETS_START_CLOSED=.*/IDLEO_MARKETS_START_CLOSED=$closed/" deploy/clusters/production/server.env
  rm -f deploy/clusters/production/server.env.bak
  scripts/go-online/secrets.sh
  git add deploy/clusters/production/server.env deploy/clusters/production/secrets
  if ! git diff --cached --quiet -- deploy/clusters/production; then
    git commit -q -m "give production its server's address, its secrets and how its countries start" -- deploy/clusters/production
  fi
  git fetch -q origin main
  git rebase -q origin/main || stop "this checkout doesn't rebase onto main: settle it by hand (git status), then run this again"
  if [[ "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]]; then
    scripts/check-changed.sh --fast || stop "a check failed, so nothing was pushed"
    # A push whose answer never comes (some networks drop it) is given up on after a minute; what GitHub says main is settles it.
    git -c http.lowSpeedLimit=1 -c http.lowSpeedTime=60 push -q origin HEAD:main || true
    [[ "$(git ls-remote origin refs/heads/main | cut -f1)" == "$(git rev-parse HEAD)" ]] || stop "main moved meanwhile: run this again"
  fi
  kubectl apply --server-side --force-conflicts -k deploy/flux >/dev/null
  flux wait --for=condition=Available deployment --all --timeout=5m >/dev/null || stop "Flux didn't start: kubectl -n flux-system get pods"
  flux create secret generic sops-age --from-file=age.agekey=private/age/production.agekey --dry-run=client -o yaml | kubectl apply -f - >/dev/null
  kubectl apply -f deploy/clusters/production/flux-system/sync.yaml >/dev/null
  say "Flux is putting the release in (the first time takes about twenty minutes)"
  wait_for_release
  local revision
  revision="$(flux get gitrepository flux-system -o jsonpath='{.status.artifact.revision}')"
  wait_until "Flux's report of the release on GitHub (commit ${revision##*:}; kubectl -n flux-system describe alert github)" 600 \
    reported_on_github "${revision##*:}"
  say "Flux reported the release on its commit on GitHub"
  wait_until "the API's certificate from Let's Encrypt (kubectl -n idleo describe certificate)" 900 \
    kubectl -n idleo wait certificate --all --for=condition=Ready --timeout=10s
  wait_until "https://api.$name answering" 600 curl -sf -m 10 "https://api.$name/actuator/health/readiness"
  say "the API answers at https://api.$name"
}

# --- 4. The attacks -----------------------------------------------------------------------------------------------

step_security() {
  will "attack the cluster as from a broken-into pod (scripts/k8s/security-test.sh): every check must pass, none excused"
  will "it kills pods on purpose, the database's primary among them, so it runs before anyone uses production"
  # What tests the image policies, 100 MB, brought before launch day as OpenTofu's plugins are.
  if $dry_run; then docker pull -q "$(sed -n 's/^kyverno_image=//p' scripts/deploy/policy-test.sh)" >/dev/null; return; fi
  open_tunnel
  scripts/k8s/security-test.sh --no-up --verbose | tee "$online/security-test.txt" ||
    stop "an attack got through, or something didn't come back: each FAIL above says which. Don't open production until it passes"
  say "$(sed -n 's/^security-test: \([0-9]* checks\), 0 failed.*/\1, every one passed/p' "$online/security-test.txt")"
}

# --- 5. The backups -----------------------------------------------------------------------------------------------

backed_up() {
  [[ -n "$(kubectl -n idleo get backups.postgresql.cnpg.io -o jsonpath='{.items[?(@.status.phase=="completed")].metadata.name}')" ]]
}
step_backups() {
  will "wait for the database's first backup to reach R2"
  will "restore it beside the live database (ops/backup/restore.sh), timed, and check its money (ops/backup/verify-ledger.sh)"
  will "remove the restored copy"
  if $dry_run; then return; fi
  open_tunnel
  wait_until "the database's first backup (kubectl -n idleo get backups)" 900 backed_up
  # A restored copy left by a run that stopped partway.
  local copy left
  for left in $(kubectl -n idleo get clusters.postgresql.cnpg.io,networkpolicies -o name | grep '/idleo-restore-rehearsal-' || true); do
    kubectl -n idleo delete "$left" >/dev/null
  done
  copy="rehearsal-$(date -u +%Y%m%d%H%M%S)"
  ops/backup/restore.sh --to latest --name "$copy" | tee "$online/last-restore.txt"
  ops/backup/verify-ledger.sh --cluster "idleo-restore-$copy" || stop "the restored database's money doesn't add up: docs/runbooks/backups.md"
  kubectl -n idleo delete cluster.postgresql.cnpg.io "idleo-restore-$copy" >/dev/null
  kubectl -n idleo delete networkpolicy "idleo-restore-$copy" >/dev/null
  say "a backup restores, and its money adds up"
}

# --- 6. The sites -------------------------------------------------------------------------------------------------

step_sites() {
  will "give GitHub what it uploads the sites with: a Pages-only token (a secret) and the sites' public settings (variables)"
  will "build the four sites on GitHub and upload them (.github/workflows/pages.yml)"
  will "check the four sites, the API and the agents' address over HTTPS (scripts/go-online/smoke.sh sites)"
  if $dry_run; then return; fi
  in_tofu output -raw pages_token | gh secret set CLOUDFLARE_PAGES_TOKEN --repo "$repository"
  local setting
  for setting in CLOUDFLARE_ACCOUNT_ID FIREBASE_API_KEY FIREBASE_AUTH_DOMAIN FIREBASE_PROJECT_ID; do
    gh variable set "$setting" --repo "$repository" --body "$(key "$setting")"
  done
  gh variable set IDLEO_RELEASE_FEED_URL --repo "$repository" --body "https://releases.$name"
  gh variable set PAGES_READY --repo "$repository" --body true
  local before run
  before="$(gh run list --repo "$repository" --workflow pages.yml --limit 1 --json databaseId --jq '.[0].databaseId // 0')"
  gh workflow run pages.yml --repo "$repository" --ref main
  run="$before"
  local deadline=$((SECONDS + 120))
  while [[ "$run" == "$before" ]]; do
    ((SECONDS < deadline)) || stop "GitHub didn't start the pages workflow: look at it under Actions"
    sleep 5
    run="$(gh run list --repo "$repository" --workflow pages.yml --limit 1 --json databaseId --jq '.[0].databaseId // 0')"
  done
  say "GitHub is building and uploading the sites (about five minutes)"
  gh run watch "$run" --repo "$repository" --exit-status --interval 15 >/dev/null ||
    stop "the sites weren't uploaded: gh run view $run --log-failed"
  # Cloudflare makes each new site's certificate in its own time.
  deadline=$((SECONDS + 1200))
  until scripts/go-online/smoke.sh sites >"$online/sites.log" 2>&1; do
    ((SECONDS < deadline)) || { cat "$online/sites.log"; stop "not every site answers as it should; docs/runbooks/going-online.md, \"If a step stops\""; }
    sleep 20
  done
  cat "$online/sites.log"
}

# --- 7. The alerts ------------------------------------------------------------------------------------------------

step_alerts() {
  will "turn production's alerts on in Grafana Cloud and send a test alert (ops/grafana/apply-rules.sh)"
  if $dry_run; then return; fi
  PRE_LAUNCH=off GRAFANA_URL="$(key GRAFANA_URL)" GRAFANA_TOKEN="$(key GRAFANA_RULES_TOKEN)" ALERTS_TO="$(key ALERTS_TO)" \
    ops/grafana/apply-rules.sh --test || stop "Grafana didn't take the alerts: what it said is above"
  say "a test alert is on its way to $(key ALERTS_TO)"
}

# --- 8. The smoke test --------------------------------------------------------------------------------------------

step_smoke() {
  if $closed; then
    will "sign in on each site, and check that nobody can start while every country is closed (scripts/go-online/smoke.sh)"
    if $dry_run; then return; fi
    scripts/go-online/smoke.sh sites sign-in closed || stop "the smoke test failed: each FAIL above says what"
    return
  fi
  will "sign in on each site, and run a job on a machine of GitHub's (scripts/go-online/smoke.sh)"
  if $dry_run; then return; fi
  scripts/go-online/smoke.sh || stop "the smoke test failed: each FAIL above says what"
}

checklist() {
  local alerts_to
  alerts_to="$(key ALERTS_TO)"
  cat <<LIST

Production is online. What's left is yours (docs/runbooks/going-online.md, "By hand, once it's up"):

  [ ] The test alert: it came to ${alerts_to:-the address in ALERTS_TO}
  [ ] A real page: stop the control plane for five minutes, and see it arrive
  [ ] Tailscale: turn off key expiry for $server_name (Machines, its ⋯ menu), or it leaves the private network in 180 days
  [ ] Yourself as the first admin: create-invites, sign in at https://app.$name with the code, then grant-admin with
      --role owner (the runbook has the lines), and sign in at https://admin.$name
  [ ] Messages between renters and hosts start paused: Flags in the console, once you're content with the legal texts
  [ ] The uptime check: UptimeRobot on https://api.$name, https://$name and https://app.$name
  [ ] Grafana's dashboards: import ops/grafana/dashboards/*.json
  [ ] The Windows app: publish its first release to https://releases.$name, then the blocklist (scripts/go-online/blocklist.sh)
      and the oldest Windows and drivers a laptop may host on (scripts/go-online/host-minimums.sh)
LIST
  if $closed; then
    cat <<LIST
  [ ] India, once its lawyer's texts are final: put them in, push, then open it in the console (docs/runbooks/markets.md)
  [ ] Then the whole smoke test, a job end to end: scripts/go-online/smoke.sh
LIST
  fi
  cat <<LIST
  [ ] A laptop on another network: install it, rent it out, run a job on it
  [ ] Put away: private/age/production.agekey, private/go-online/made.env and private/go-online/ca/root.key
  [ ] Take the Grafana alert token (GRAFANA_RULES_TOKEN) away again; it's an admin's

LIST
}

if $rehearsed; then return 0; fi

current=""
finish() {
  local status=$?
  close_tunnel
  ((status == 0)) || [[ -z "$current" ]] ||
    say "stopped in step $current. Once that's put right: scripts/go-online/launch.sh$($closed && echo ' --closed') --from $current"
}
trap finish EXIT
if ! $dry_run; then
  private_folder
  umask 022
fi
for ((number = 1; number <= ${#steps[@]}; number++)); do
  ((number >= from)) || continue
  current="$number"
  step="${steps[number - 1]}"
  printf '\n== %d of %d: %s\n' "$number" "${#steps[@]}" "$step"
  # In a shell of its own, so that a step's own clean-up on the way out is never another's.
  (set -e; "step_$step")
done
current=""
if $dry_run; then
  printf '\nThen it prints what is left to do by hand:\n'
fi
checklist
