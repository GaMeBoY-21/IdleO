#!/usr/bin/env bash
# Builds the four sites as production serves them from Cloudflare Pages (docs/runbooks/deployment.md): web/dist-website,
# web/dist, web/dist-host and web/dist-admin, each with Pages' own _headers and _redirects. Every address comes from the
# domain (deploy/domain.env). The pages workflow runs it, then uploads each.
#
#   scripts/go-online/build-sites.sh
#
# It reads, from the environment, CLOUDFLARE_ACCOUNT_ID (the address uploads and downloads go to) and Firebase's
# FIREBASE_API_KEY, FIREBASE_AUTH_DOMAIN and FIREBASE_PROJECT_ID, none of them secret: a visitor's browser is told each.
set -euo pipefail
cd "$(dirname "$0")/../.."
domain="${IDLEO_DOMAIN:-$(sed -n 's/^IDLEO_DOMAIN=//p' deploy/domain.env)}"
: "${CLOUDFLARE_ACCOUNT_ID:?is missing}" "${FIREBASE_API_KEY:?is missing}" "${FIREBASE_AUTH_DOMAIN:?is missing}" "${FIREBASE_PROJECT_ID:?is missing}"
IDLEO_RELEASE="$(git rev-parse HEAD)"
export IDLEO_RELEASE IDLEO_DEPLOYMENT=production
export IDLEO_SITE_URL="https://$domain" IDLEO_APP_URL="https://app.$domain" IDLEO_HOST_URL="https://host.$domain" IDLEO_ADMIN_URL="https://admin.$domain"
export VITE_API_URL="https://api.$domain" VITE_STORAGE_URL="https://$CLOUDFLARE_ACCOUNT_ID.r2.cloudflarestorage.com"
export VITE_CHECKOUT_URL=https://checkout.razorpay.com/v1/checkout.js VITE_AUTH=firebase
export VITE_FIREBASE_API_KEY="$FIREBASE_API_KEY" VITE_FIREBASE_AUTH_DOMAIN="$FIREBASE_AUTH_DOMAIN" VITE_FIREBASE_PROJECT_ID="$FIREBASE_PROJECT_ID"
# The invite-only pilot (ADR 0070, deploy/clusters/production/server.env) signs in with Google and email only.
if [[ "$(sed -n 's/^IDLEO_PILOT=//p' deploy/clusters/production/server.env)" == true ]]; then
  export IDLEO_PHONE_SIGN_IN=off
fi
# On since Firebase enforces the password policy; off takes passwords out again, and codes and Google still sign everyone in
# (ADR 0084, docs/runbooks/identity-provider-setup.md section 4).
export IDLEO_PASSWORD_SIGN_IN=on
cd web
pnpm install --frozen-lockfile
pnpm build
pnpm build:site
for site in dist-website dist dist-host dist-admin; do
  [[ -s "$site/index.html" && -s "$site/_headers" ]] || { echo "build-sites: web/$site isn't a whole site" >&2; exit 1; }
done
