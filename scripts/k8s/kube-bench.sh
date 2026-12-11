#!/usr/bin/env bash
# Runs kube-bench's CIS benchmark for k3s against the Mac's cluster (ADR 0048), or production's
# (IDLEO_CLUSTER=production), as a one-off Job in kube-system (the one
# namespace that may read the node's own files and processes, which is what the benchmark checks), and writes its
# report to private/k8s/logs/kube-bench.txt. What it found, what was fixed and why the rest stays, is in ADR 0048; the
# server's k3s flags are deploy/k3s/server/config.yaml.
#
#   scripts/k8s/kube-bench.sh [benchmark]     k3s-cis-1.9 when not given: the newest k3s benchmark kube-bench v0.16.0
#                                             has targets for (its 1.10 and 1.11 folders have none yet)
set -euo pipefail
log() { printf 'kube-bench: %s\n' "$*"; }
fail() { printf 'kube-bench: FAIL: %s\n' "$*" >&2; exit 1; }
on_production=yes # lib.sh reads it
. "$(dirname "$0")/lib.sh"
cd "$k8s_root"
cluster_exists || fail "there's no cluster; scripts/k8s/up.sh makes it"
benchmark="${1:-k3s-cis-1.9}"
image=ghcr.io/gameboy-21/ci-images:kube-bench-v0.16.0@sha256:75506f222d1eb6ce2a751a5533bdc0a3b54c898e2e49e7751d0ee22cfb862679
report="$k8s_state/logs/kube-bench.txt"
mkdir -p "$(dirname "$report")"

kubectl -n kube-system delete job kube-bench --ignore-not-found >/dev/null
python3 - "$image" "$benchmark" <<'PY' | kubectl apply -f - >/dev/null
import json, sys
image, benchmark = sys.argv[1:]
mounts = ["/var/lib/rancher", "/etc/rancher", "/var/lib/kubelet", "/etc/passwd", "/etc/group"]
name = lambda path: path.strip("/").replace("/", "-")
print(json.dumps({
    "apiVersion": "batch/v1", "kind": "Job", "metadata": {"name": "kube-bench", "namespace": "kube-system"},
    "spec": {"backoffLimit": 0, "ttlSecondsAfterFinished": 600, "template": {"spec": {
        "hostPID": True, "restartPolicy": "Never", "automountServiceAccountToken": False,
        "containers": [{"name": "kube-bench", "image": image,
                        "command": ["kube-bench", "run", "--benchmark", benchmark],
                        "volumeMounts": [{"name": name(p), "mountPath": p, "readOnly": True} for p in mounts]}],
        "volumes": [{"name": name(p), "hostPath": {"path": p}} for p in mounts]}}}}))
PY
deadline=$((SECONDS + 300))
until [[ -n "$(kubectl -n kube-system get job kube-bench -o jsonpath='{.status.succeeded}{.status.failed}')" ]]; do
  ((SECONDS < deadline)) || fail "kube-bench didn't finish within 300 s"
  sleep 2
done
kubectl -n kube-system logs job/kube-bench >"$report"
kubectl -n kube-system delete job kube-bench >/dev/null
log "the report is in private/k8s/logs/kube-bench.txt:"
grep -E '^\[(FAIL|WARN)\]|checks (PASS|FAIL|WARN|INFO)' "$report" || true
# Each of these is accepted in ADR 0048, with why: the benchmark looks for files and processes k3s doesn't have, or for
# what k3s does another way. Anything else that fails is new.
accepted="1.1.9 1.1.10 1.1.20 1.2.1 1.2.4 1.2.5 1.2.6 1.2.7 1.2.8 1.2.10 1.2.14 1.2.15 1.2.22 1.2.24 1.2.25 1.2.26 1.2.29
  1.3.2 1.3.3 1.3.4 1.3.5 1.4.1 1.4.2 4.2.4 5.1.1 5.1.3 5.1.5 5.1.6"
grep -q 'checks PASS' "$report" || fail "kube-bench didn't finish its checks; its report says why"
new=""
for check in $(sed -n 's/^\[FAIL\] \([0-9.]*\) .*/\1/p' "$report" | sort -u); do
  grep -qw -- "${check//./\\.}" <<<"$accepted" || new="$new $check"
done
[[ -z "$new" ]] || fail "checks that ADR 0048 doesn't accept:$new"
log "every check that failed is one ADR 0048 accepts"
