#!/usr/bin/env bash
# Run the control plane on this machine with the local profile, and only that.
# Loads control-plane/.env if present, and refuses to start if anything asks
# for the prod profile, so production settings can never leak into a local run.
#
# It uses compose.yaml's development services, whatever .env says of the real ones:
# those are ./start.sh --real's alone (docs/runbooks/real-services.md), which also
# keeps them inside their free plans.
set -euo pipefail

cd "$(dirname "$0")/.."

if [[ -f .env ]]; then
  set -a
  # shellcheck source=/dev/null
  . ./.env
  set +a
fi

for var in SPRING_PROFILES_ACTIVE SPRING_PROFILES_INCLUDE; do
  value="${!var:-}"
  lower="$(printf '%s' "$value" | tr '[:upper:]' '[:lower:]')"
  if [[ "$lower" == *prod* ]]; then
    echo "run-local: $var=$value asks for the prod profile. Local runs use only the local profile; unset it (and remove it from .env)." >&2
    exit 1
  fi
done

# The development services, even if .env holds the real ones' settings.
root="$(cd .. && pwd)"
# shellcheck source=scripts/lib/real-services.sh
. "$root/scripts/lib/real-services.sh"
real_services_forget

if [[ ! -f ../private/dev-ca/root.pem ]]; then
  echo "run-local: no development CA yet. Run scripts/dev-ca.sh first." >&2
  exit 1
fi

exec ./mvnw spring-boot:run -Dspring-boot.run.profiles=local "$@"
