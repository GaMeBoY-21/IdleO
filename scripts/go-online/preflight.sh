#!/usr/bin/env bash
# What production still needs, in order (docs/runbooks/going-online.md): every account, key, record and tool, each checked
# without ever printing it. Exit 0 once launch.sh may run. Run it as often as you like: it changes nothing but making the
# file the keys go in.
#
#   scripts/go-online/preflight.sh
#   scripts/go-online/preflight.sh --closed   for launch.sh --closed: India's legal texts can come later
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
closed=false
case "${1:-}" in
  "") ;;
  --closed) closed=true ;;
  *) sed -n '2,7p' "$0"; exit 2 ;;
esac
trap 'echo; stop "you stopped it; nothing was changed. Run it again when you like"' INT
private_folder
runbook=docs/runbooks/going-online.md
left=0
ready() { printf '  ready  %s\n' "$1"; }
# $1 what's to do, $2 the runbook's section, then each thing to do as a line of its own.
to_do() {
  left=$((left + 1))
  printf '  TO DO  %s  (%s#%s)\n' "$1" "$runbook" "$2"
  shift 2
  printf '           - %s\n' "$@"
}
# Runs the rest for at most $1 seconds: one that asks the internet is never waited on for longer.
within() { (perl -e 'alarm shift; exec @ARGV or exit 127' "$@") 2>/dev/null; }

if [[ ! -e "$keys_file" ]]; then
  (umask 077 && cp "$root/scripts/go-online/keys.example.env" "$keys_file")
  say "made private/go-online/keys.env: type each key there; the runbook says where each comes from"
fi
chmod 600 "$keys_file"

echo
echo "Production at $(domain) (deploy/domain.env; if you bought another name, put it there):"
echo
echo "This network"
python3 "$root/scripts/go-online/accounts.py" network "$keys_file" || left=$((left + 1))

echo
echo "This Mac"
missing=()
for tool in docker kubectl helm sops age jq gh openssl; do command -v "$tool" >/dev/null || missing+=("$tool"); done
if ((${#missing[@]} == 0)); then ready "its tools"; else
  to_do "its tools" this-mac "install: ${missing[*]} (brew install <name>; Docker Desktop for docker)"
fi
if docker info >/dev/null 2>&1; then ready "Docker"; else to_do "Docker" this-mac "start Docker Desktop"; fi
if within 20 gh auth status >/dev/null 2>&1; then ready "GitHub's command line"; else to_do "GitHub's command line" this-mac "run: gh auth login"; fi
if [[ "$(tailscale_cli status --json 2>/dev/null | jq -r .BackendState 2>/dev/null)" == Running ]]; then ready "Tailscale"; else
  to_do "Tailscale" the-private-network "install Tailscale (tailscale.com/download), open it and sign in"
fi
branch="$(git -C "$root" branch --show-current)"
problems=()
within 60 git -C "$root" fetch -q origin main || problems+=("GitHub's main couldn't be read just now: run this again")
[[ "$branch" == main ]] || problems+=("this checkout is on ${branch:-no branch}: run these scripts from main")
[[ -z "$(git -C "$root" status --porcelain -uno)" ]] || problems+=("it has changes that aren't committed")
[[ "$(git -C "$root" rev-parse HEAD)" == "$(git -C "$root" rev-parse origin/main 2>/dev/null)" ]] || problems+=("it isn't what GitHub has: run git pull")
if ((${#problems[@]} == 0)); then ready "this checkout"; else to_do "this checkout" this-mac "${problems[@]}"; fi

echo
echo "Accounts and keys (typed in private/go-online/keys.env)"
python3 "$root/scripts/go-online/accounts.py" check "$keys_file" || left=$((left + 1))

echo
echo "The legal texts"
# Production refuses to start while an open country's texts are drafts (OpenMarketsGuard): India's four pages, each with
# its version in legal.texts.in (docs/site/legal/README.md).
problems=()
for page in terms privacy host-terms refunds; do
  [[ -s "$root/docs/site/legal/in/$page.md" ]] || problems+=("a text for docs/site/legal/in/$page.md")
done
grep -qE '^ +(terms|privacy|host-terms|refund-policy)-version: .*draft' "$root/control-plane/src/main/resources/application.yaml" &&
  problems+=("each text's own version in place of the drafts', in legal.texts.in and legal.notices (control-plane/src/main/resources/application.yaml)")
if ((${#problems[@]} == 0)); then ready "India's terms, privacy notice, host terms and refund policy"
elif $closed; then
  # With every country closed nobody agrees to anything yet, and the console won't open India until these are in.
  printf '  later  %s  (%s#%s)\n' "India's terms, privacy notice, host terms and refund policy, before India opens" "$runbook" the-legal-texts
else
  to_do "India's terms, privacy notice, host terms and refund policy" the-legal-texts "${problems[@]}"
fi

echo
echo "Made on this Mac"
if [[ -s "$root/private/age/production.agekey" ]] && grep -q 'deploy/clusters/production/secrets' "$root/.sops.yaml"; then
  ready "production's age key"
else
  to_do "production's age key" productions-own-keys "run: scripts/deploy/age-key.sh production" \
    "put the contents of private/age/production.agekey in the password manager" "commit .sops.yaml and push it"
fi
if [[ -s "$online/ca/server-chain.pem" && -s "$cluster_folder/agents-root.pem" ]] &&
  openssl x509 -in "$online/ca/server.pem" -noout -subject 2>/dev/null | grep -q "agents.$(domain)"; then
  ready "the agents' certificates"
else
  to_do "the agents' certificates" productions-own-keys "run: scripts/go-online/certificates.sh" \
    "commit deploy/clusters/production/agents-root.pem and push it"
fi
# The keys secrets.sh seals with (invite codes, admins' second factors, PANs, registry tokens, message bodies, ADR
# 0079, and renters' job secrets, ADR 0088): made the first time and kept in made.env. One there that isn't 32 bytes would leave the control plane unable to
# start, or every sealed thing unreadable once it's replaced.
bad_keys=()
for name in INVITE_CODE_KEY ADMIN_TOTP_KEY PAN_KEY REGISTRY_TOKEN_KEY MESSAGING_SEAL_KEY JOB_SECRETS_KEY; do
  value="$(key "$name" "$online/made.env")"
  [[ -z "$value" || "$(printf '%s' "$value" | openssl base64 -d -A 2>/dev/null | wc -c | tr -d ' ')" == 32 ]] ||
    bad_keys+=("$name")
done
if ((${#bad_keys[@]} == 0)); then ready "the sealing keys (launch.sh makes any not yet in private/go-online/made.env)"; else
  to_do "the sealing keys" productions-own-keys \
    "put back from the password manager, in private/go-online/made.env: ${bad_keys[*]} (each 32 bytes in base64)"
fi
if [[ -s "$root/agent/release-keys/release.pub" ]]; then ready "the Windows app's release key"; else
  to_do "the Windows app's release key" productions-own-keys \
    "run: scripts/release/new-release-key.sh <a file on a USB drive>" "commit agent/release-keys/release.pub and push it"
fi

echo
if [[ "$(sed -n 's/^IDLEO_PILOT=//p' "$root/deploy/clusters/production/server.env")" == true ]]; then
  echo "Not needed in the pilot (ADR 0070): Razorpay, RazorpayX, phone sign-in and a code-signing certificate. It runs on free"
  echo "credit, top-ups and payouts paused, and its sites offer Google and email. going-live-payments.md ends it."
else
  echo "The pilot is over (IDLEO_PILOT isn't true): going-live-payments.md says what payments, payouts and phone sign-in need."
fi
echo
if ((left == 0)); then say "ready: run scripts/go-online/launch.sh$($closed && echo ' --closed')"; else
  say "not ready yet: the first TO DO is the next thing to do"
  exit 1
fi
