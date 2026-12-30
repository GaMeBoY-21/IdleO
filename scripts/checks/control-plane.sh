#!/usr/bin/env bash
# The control plane's checks: its migrations held to expand and contract (migrations.sh), and a clean build, so a
# warning in a file edited earlier can't hide behind an incremental compile (.github/workflows/control-plane.yml runs
# this; so does scripts/check-all.sh).
set -euo pipefail
. "$(dirname "$0")/../lib/quiet.sh"
quiet_entry control-plane "$@"
set -- ${QUIET_ARGS[@]+"${QUIET_ARGS[@]}"}
# Expand and contract first: a migration both releases can't run with fails in a second, not after the build.
"$(dirname "$0")/migrations.sh"
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root/control-plane"
# --fast (scripts/check-changed.sh): a clean compile of the sources and tests (so a warning can't hide), the formatting, and
# the tests of the classes that changed (a changed class's own tests, by name, and a changed test), the template tests
# when a job catalog changes, and the
# cross-cutting tests when a change touches a migration, an endpoint, a notification kind or the personal-data map;
# no full verify.
if [[ -n "${IDLEO_FAST:-}" ]]; then
  tests="$(printf '%s\n' "${IDLEO_CHANGED_FILES:-}" | python3 -c '
import glob, os, sys
names = set()
for line in sys.stdin:
    path = line.strip()
    if not path.startswith("control-plane/src/") or not path.endswith(".java"):
        continue
    stem = os.path.basename(path)[:-5]
    if "/src/test/" in path:
        names.add(stem)
    else:
        for test in glob.glob("src/test/**/*.java", recursive=True):
            base = os.path.basename(test)[:-5]
            if base.startswith(stem) and base.endswith(("Test", "Tests")):
                names.add(base)
print(",".join(sorted(names)))
')"
  # And the cross-cutting tests, when a change touches what they read (scripts/lib/suites.sh).
  # shellcheck source=scripts/lib/suites.sh
  . "$root/scripts/lib/suites.sh"
  while IFS= read -r file; do
    if [[ -n "$file" ]] && cross_cutting_change "$root" "$file"; then
      tests="$( { [[ -z "$tests" ]] || tr , '\n' <<<"$tests"; printf '%s\n' "${CROSS_CUTTING_TESTS[@]}"; } | sort -u | paste -sd, -)"
      break
    fi
  done <<<"${IDLEO_CHANGED_FILES:-}"
  # And the template tests, when a job catalog changes: they read templates/, which no class is named after.
  if grep -qE '^templates/.*\.ya?ml$' <<<"${IDLEO_CHANGED_FILES:-}"; then
    tests="$( { [[ -z "$tests" ]] || tr , '\n' <<<"$tests"; template_tests "$root"; } | sort -u | paste -sd, -)"
  fi
  # And the privacy notice's periods, when the notice or any place a period is set changes.
  if grep -qE "$PERIOD_SOURCES" <<<"${IDLEO_CHANGED_FILES:-}"; then
    tests="$( { [[ -z "$tests" ]] || tr , '\n' <<<"$tests"; echo PrivacyNoticePeriodsTests; } | sort -u | paste -sd, -)"
  fi
  if [[ -n "$tests" ]]; then
    ./mvnw -B -q clean spotless:check test -Dtest="$tests" -Dsurefire.failIfNoSpecifiedTests=false
  else
    ./mvnw -B -q clean spotless:check test-compile
  fi
  exit 0
fi
./mvnw -B clean verify
