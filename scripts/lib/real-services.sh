# The real services' settings for ./start.sh --real (docs/runbooks/real-services.md), and their names for
# control-plane/scripts/run-local.sh, which leaves them alone. Sourced; needs root, the repository.
# shellcheck shell=bash

# file | variable | what it looks like (a regular expression) | the same for a person | the runbook's section
real_settings=(
  "web/.env.local|VITE_FIREBASE_API_KEY|^[^<>]+\$|the web app's apiKey|Sign-in"
  "web/.env.local|VITE_FIREBASE_AUTH_DOMAIN|^[^<>/]+\$|<project-id>.firebaseapp.com|Sign-in"
  "web/.env.local|VITE_FIREBASE_PROJECT_ID|^[a-z0-9-]+\$|your project id|Sign-in"
  "control-plane/.env|IDENTITY_ISSUERS_0_ISSUERURI|^https://securetoken\.google\.com/[a-z0-9-]+\$|https://securetoken.google.com/<project-id>|Sign-in"
  "control-plane/.env|IDENTITY_ISSUERS_0_AUDIENCE|^[a-z0-9-]+\$|your project id|Sign-in"
  "control-plane/.env|RAZORPAY_KEY_ID|^rzp_test_|rzp_test_…, never a live key|Payments in"
  "control-plane/.env|RAZORPAY_KEY_SECRET|^[^<>]+\$|the key's secret|Payments in"
  "control-plane/.env|RAZORPAY_WEBHOOK_SECRET|^[^<>]{16,}\$|16 or more characters you make up|Payments in"
  "control-plane/.env|RAZORPAYX_KEY_ID|^rzp_test_|rzp_test_…, never a live key|Payouts"
  "control-plane/.env|RAZORPAYX_KEY_SECRET|^[^<>]+\$|the key's secret|Payouts"
  "control-plane/.env|RAZORPAYX_WEBHOOK_SECRET|^[^<>]{16,}\$|16 or more characters you make up|Payouts"
  "control-plane/.env|RAZORPAYX_ACCOUNT_NUMBER|^[0-9]+\$|test mode's account number|Payouts"
  "control-plane/.env|MAIL_PASSWORD|^re_|Resend's API key, re_…|Email"
  "control-plane/.env|NOTIFICATIONS_EMAIL_ONLY_TO|^[^<>@ ]+@[^<>@ ]+\$|the address your Resend account was made with|Email"
  "control-plane/.env|SESSIONS_STORAGE_R2_ACCOUNT_ID|^[0-9a-f]{32}\$|32 characters, 0-9 and a-f|Files"
  "control-plane/.env|SESSIONS_STORAGE_ACCESS_KEY_ID|^[0-9a-f]{32}\$|32 characters, 0-9 and a-f|Files"
  "control-plane/.env|SESSIONS_STORAGE_SECRET_ACCESS_KEY|^[0-9a-f]{64}\$|64 characters, 0-9 and a-f|Files"
  "control-plane/.env|SESSIONS_STORAGE_R2_API_TOKEN|^[^<>]+\$|a Cloudflare API token|Files"
  "control-plane/.env|OTLP_ENDPOINT|^https://.+/otlp/?\$|https://otlp-gateway-….grafana.net/otlp|Metrics and logs"
  "control-plane/.env|OTLP_AUTHORIZATION|^Basic [A-Za-z0-9+/=]+\$|Basic and the base64 of <instance id>:<token>|Metrics and logs"
)
# RazorpayX's own three: with none of them, payouts are off (the webhook secret is made up here, so it doesn't count). One of
# them, and all of "Payouts" is needed.
real_payouts_keys=(RAZORPAYX_KEY_ID RAZORPAYX_KEY_SECRET RAZORPAYX_ACCOUNT_NUMBER)
# Used when they're there: a sender on our own domain, Resend's webhook, and erasing accounts at Firebase too.
real_optional=(NOTIFICATIONS_EMAIL_FROM NOTIFICATIONS_EMAIL_WEBHOOK_SECRET IDENTITY_PROVIDER_ADMIN_CREDENTIALS)

# A section of the runbook, as a link.
real_section() { printf 'docs/runbooks/real-services.md#%s' "$(printf '%s' "$1" | tr 'A-Z ' 'a-z-')"; }

# The value of $2 in the file $1, without the quotes round it; nothing if it isn't there. The file is read, never run.
real_setting() {
  [[ -f "$root/$1" ]] || return 0
  sed -n "s/^[[:space:]]*\(export[[:space:]]\{1,\}\)\{0,1\}$2=//p" "$root/$1" | tail -1 |
    sed -e 's/[[:space:]]*$//' -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'\$/\1/"
}

# Reads and exports every setting, or lists each one that's missing or wrong, with its file, variable and the runbook's
# section, and returns 1. Sets real_payouts: false while RazorpayX has no key here, and then none of its settings is kept.
real_services_settings() {
  local entry file name pattern looks section value missing=0
  real_payouts=false
  for name in "${real_payouts_keys[@]}"; do
    [[ -z "$(real_setting control-plane/.env "$name")" ]] || real_payouts=true
  done
  for entry in "${real_settings[@]}"; do
    IFS='|' read -r file name pattern looks section <<<"$entry"
    if [[ "$section" == Payouts ]] && ! $real_payouts; then
      unset "$name"
      continue
    fi
    value="$(real_setting "$file" "$name")"
    if [[ -z "$value" ]]; then
      printf '  %-20s %-36s missing (%s)\n      %s\n' "$file" "$name" "$looks" "$(real_section "$section")"
      missing=$((missing + 1))
    elif ! [[ "$value" =~ $pattern ]]; then
      printf '  %-20s %-36s should be %s\n      %s\n' "$file" "$name" "$looks" "$(real_section "$section")"
      missing=$((missing + 1))
    else
      export "$name=$value"
    fi
  done
  for name in "${real_optional[@]}"; do
    value="$(real_setting control-plane/.env "$name")"
    [[ -z "$value" ]] || export "$name=$value"
  done
  if ! command -v cloudflared >/dev/null; then
    printf '  %-20s %-36s missing (brew install cloudflared)\n      %s\n' "this Mac" cloudflared "$(real_section Webhooks)"
    missing=$((missing + 1))
  fi
  if ((missing == 0)) && [[ "$IDENTITY_ISSUERS_0_AUDIENCE" != "$VITE_FIREBASE_PROJECT_ID" ||
    "$IDENTITY_ISSUERS_0_ISSUERURI" != "https://securetoken.google.com/$VITE_FIREBASE_PROJECT_ID" ]]; then
    printf '  the project id differs between web/.env.local (VITE_FIREBASE_PROJECT_ID) and control-plane/.env (IDENTITY_ISSUERS_0_*)\n      %s\n' "$(real_section Sign-in)"
    missing=1
  fi
  ((missing == 0))
}

# Forgets every one of them, for a control plane on the development services (run-local.sh).
real_services_forget() {
  local entry name
  for entry in "${real_settings[@]}"; do
    IFS='|' read -r _ name _ <<<"$entry"
    unset "$name"
  done
  unset "${real_optional[@]}"
}
