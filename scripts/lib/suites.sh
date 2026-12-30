#!/usr/bin/env bash
# The suites and which files each one answers for: the one place scripts/check-all.sh and scripts/check-changed.sh
# read. Source it; don't run it.
#
# A suite's checks are scripts/checks/<suite>.sh, except drill, web-browser, e2e, k8s, gitops and security
# (suite_command). Its
# paths follow the workflows' `paths:` filters (.github/workflows/*.yml), so a change runs what CI would run for it.

ALL_SUITES=(agent cli scanner control-plane ops drill proto distro images sdk web deploy workflows web-browser e2e k8s gitops security)

# suite_command SUITE: runs the suite, from the repository root, and returns its status.
suite_command() {
  local root="$1" suite="$2"
  case "$suite" in
    agent | cli | scanner | control-plane | ops | proto | distro | images | sdk | web | deploy | workflows) "$root/scripts/checks/$suite.sh" ;;
    # The restore drill runs on the Mac's cluster (ADR 0047): up.sh brings it up (stopping ./start.sh's stack) or
    # updates it.
    drill) "$root/scripts/k8s/up.sh" && "$root/ops/backup/drill.sh" ;;
    web-browser) "$root/scripts/e2e/agent-online.sh" --web ;;
    e2e) "$root/scripts/e2e/agent-online.sh" && "$root/scripts/e2e/real-runner.sh" && "$root/scripts/e2e/start-check.sh" ;;
    # The Mac's cluster from the images up, and the proof (ADR 0045); up.sh stops ./start.sh's stack first.
    k8s) "$root/scripts/k8s/up.sh" && "$root/scripts/k8s/smoke.sh" ;;
    # The same cluster under Flux, and its canaries: a good release, a bad one rolled back, an old agent (ADR 0046).
    gitops) "$root/scripts/k8s/canary-test.sh" ;;
    # The same cluster under Flux, attacked from a broken-into pod: every attempt must fail (ADR 0048).
    security) "$root/scripts/k8s/security-test.sh" ;;
    *)
      echo "no suite called $suite; the suites are: ${ALL_SUITES[*]}" >&2
      return 2
      ;;
  esac
}

# The control plane's cross-cutting tests: each reads every module at once (the schemas, the personal-data map with its
# export and erasure, every admin response and write, every notification kind and the page its email opens, who may
# reach each endpoint, which admin role may call which), so a change in one module turns them red without touching a
# class they're named after.
# check-changed --fast runs them (scripts/checks/control-plane.sh) whenever cross_cutting_change says a file does.
# shellcheck disable=SC2034 # read by scripts/checks/control-plane.sh
CROSS_CUTTING_TESTS=(FlywayMigrationTests PersonalDataMapTests ExportTests ErasureTests AdminMaskingTests
  AdminSafeWritesTests NotificationChoicesTests EveryEmailTests AccessMatrixTests AdminPermissionMatrixTests)

# cross_cutting_change ROOT PATH: whether a changed file (PATH, relative to ROOT) touches what the cross-cutting tests
# read: a migration, an endpoint (/v1, /admin or any other mapping), what each admin role may do, a notification kind
# or its email, the personal-data map, or a site's list of pages an email can link to. A removed control-plane class
# counts too: there is nothing left to read to rule it out.
cross_cutting_change() {
  local root="$1" path="$2"
  case "$path" in
    control-plane/src/main/resources/db/migration/*) return 0 ;;
    control-plane/src/main/java/com/idleo/controlplane/notifications/internal/NotificationKind.java) return 0 ;;
    control-plane/src/main/java/com/idleo/controlplane/notifications/internal/Messages.java) return 0 ;;
    control-plane/src/main/java/com/idleo/controlplane/identity/internal/AdminPermissions.java) return 0 ;;
    docs/reference/personal-data-map.md) return 0 ;;
    web/src/sites/*/screens.ts | web/src/sites/host/paths.ts | web/src/sites/screen-modules.ts) return 0 ;;
    control-plane/src/main/java/*.java)
      [[ ! -f "$root/$path" ]] || grep -qE '@(Request|Get|Post|Put|Patch|Delete)Mapping\b' "$root/$path"
      ;;
    *) return 1 ;;
  esac
}

# Where the periods the privacy notice promises are written and set (PrivacyNoticePeriodsTests reads each).
# shellcheck disable=SC2034 # read by scripts/checks/control-plane.sh
PERIOD_SOURCES='^(docs/site/legal/.*/privacy\.md|control-plane/src/main/resources/application(-cluster|-prod)?\.yaml|deploy/helm/idleo/values\.yaml|deploy/k3s/server/config\.yaml|infra/server/keep-logs\.py|ops/backup/r2-audit-lock\.json)$'

# template_tests ROOT: the control plane's tests that read the job catalogs (templates/) or the code that parses them, one
# class a line. Found by looking, so a new test can't be left off a list.
template_tests() {
  grep -rlE '\.\./templates/|TemplateCatalog\b' "$1/control-plane/src/test/java" | sed 's|.*/||; s|\.java$||' | grep -E 'Tests?$' | sort -u
}

# suites_for_path PATH: the suites a changed file (relative to the root) puts in play, one per line. First match wins
# for the directory a file lives in; the prefixes below are the whole map.
suites_for_path() {
  case "$1" in
    scripts/checks/migrations.sh) echo control-plane ;;
    scripts/checks/*.sh) local s="${1#scripts/checks/}"; echo "${s%.sh}" ;;
    # The server's images (ADR 0045): what they're built from runs the cluster's proof (.github/workflows/k8s.yml).
    scanner/Dockerfile*) echo scanner e2e k8s ;;
    control-plane/Dockerfile* | web/Dockerfile*) echo k8s ;;
    web/scripts/nginx-config.ts) echo web web-browser k8s ;;
    # ./start.sh's PostgreSQL (WAL-G); its first start makes the database's two users, which the control plane's tests
    # check.
    ops/postgres/*) echo ops control-plane ;;
    # The domain every build is made for (ADR 0069).
    deploy/domain.env) echo deploy agent web ;;
    # Periods the privacy notice promises (PERIOD_SOURCES).
    deploy/helm/idleo/values.yaml | deploy/k3s/server/config.yaml) echo deploy k8s gitops security control-plane ;;
    infra/server/keep-logs.py) echo control-plane deploy ;;
    ops/backup/r2-audit-lock.json) echo control-plane drill ops ;;
    deploy/* | .sops.yaml) echo deploy k8s gitops security ;;
    scripts/deploy/* | scripts/images/trivyignore.yaml | scripts/images/scan-gate*) echo deploy ;;
    scripts/k8s/*) echo k8s gitops security ;;
    # The workflows themselves, and the update bots' settings beside them.
    .github/workflows/* | .github/actions/*) echo workflows ;;
    agent/distro/*) echo agent distro e2e ;;
    agent/images/*) echo images ;;
    # Setup's words on which cards host are held to the website's (web/scripts/site/hardware-words.test.ts).
    agent/setup/src/ipc.rs) echo agent web e2e ;;
    agent/*) echo agent e2e ;;
    cli/src/error.rs) echo cli sdk e2e ;;
    cli/*) echo cli e2e ;;
    scanner/*) echo scanner e2e ;;
    # The console's words are checked against the codes the migrations allow (web/src/features/admin/finish.test.tsx).
    control-plane/src/main/resources/db/migration/*) echo control-plane web e2e ;;
    control-plane/*) echo control-plane e2e ;;
    # A change to the agent protocol reaches both ends.
    proto/*) echo proto agent control-plane e2e ;;
    # The API contract is read by the control plane, both clients and the web app.
    api/cuda-drivers.json) echo agent control-plane e2e ;;
    # Which cards may host and the GPU memory classes: read by everything that lists them.
    api/gpu-classes.json) echo agent cli control-plane sdk web e2e ;;
    api/*) echo control-plane cli sdk web e2e ;;
    templates/*) echo control-plane web e2e ;;
    locales/*) echo control-plane web agent ;;
    # The pages each site has: the control plane's emails and links must open one of them (EveryEmailTests).
    web/src/sites/*/screens.ts | web/src/sites/host/paths.ts | web/src/sites/screen-modules.ts) echo web web-browser control-plane ;;
    web/*) echo web web-browser ;;
    # The job image carries the checkpoint helpers, and its check runs their examples.
    sdk/python/idleo/__init__.py | sdk/python/idleo/checkpoint.py | sdk/python/idleo/torch_checkpoint.py | sdk/python/examples/*) echo sdk images e2e ;;
    sdk/*) echo sdk e2e ;;
    # What the control plane exports and erases of a person is checked against the map (ExportTests, ErasureTests).
    docs/reference/personal-data-map.md) echo control-plane ;;
    docs/site/generated/*) echo cli sdk web ;;
    docs/site/legal/*) echo web control-plane ;;
    docs/site/*) echo web ;;
    docs/runbooks/alerts.md | ops/alerts/* | ops/alertmanager/* | ops/grafana/*) echo ops ;;
    ops/backup/*) echo drill ops ;;
    scripts/ops/*) echo ops ;;
    scripts/go-public/*) echo agent ;;
    scripts/lib/stack.sh) echo e2e k8s ;;
    scripts/e2e/* | scripts/lib/real-services.sh | scripts/real/* | start.sh) echo e2e ;;
    scripts/lib/toolchains.sh | scripts/check-all.sh | scripts/check-changed.sh | scripts/lib/suites.sh | scripts/lib/quiet.sh) echo "" ;;
    *) echo "" ;;
  esac
}
