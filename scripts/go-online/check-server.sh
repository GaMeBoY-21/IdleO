#!/usr/bin/env bash
# Run on the server itself, as root, once it has set itself up (infra/server/set-up.sh): whether it is the hardened k3s
# server it should be, before anything is deployed to it. launch.sh sends it there; the server workflow runs it on a
# machine GitHub lends. A line for each check, and one FAIL exits non-zero.
#
# What the cluster adds on top, the network policies and who may run what, is scripts/k8s/security-test.sh's to prove, once
# the cluster runs something.
set -euo pipefail

failures=0
check() {
  if [[ "$2" == "$3" ]]; then printf 'server: PASS %s: %s\n' "$1" "$2"; else
    printf 'server: FAIL %s: %s (must be %s)\n' "$1" "${2:-nothing}" "$3"
    failures=$((failures + 1))
  fi
}
kubectl() { /usr/local/bin/k3s kubectl "$@"; }

check "it set itself up" "$([[ -e /etc/idleo/set-up-finished ]] && echo finished)" finished
check "k3s" "$(systemctl is-active k3s || true)" active
check "its own firewall" "$(systemctl is-active idleo-firewall || true)" active
check "Tailscale's service" "$(systemctl is-active tailscaled || true)" active
check "Secrets encrypted at rest" "$(k3s secrets-encrypt status 2>/dev/null | sed -n 's/^Encryption Status: //p')" Enabled
check "the API's audit log" "$([[ -s /var/lib/rancher/k3s/server/logs/audit.log ]] && echo written)" written
# The system and access logs, kept 180 days (CERT-In; docs/runbooks/server-logs.md): a file of each kept in the last day.
# Just after midnight (UTC) today's may not be started, as yesterday's took what came before; on a server that has only just
# set itself up the pods may not have printed yet, so the keeper turns again for up to two minutes.
check "the logs kept 180 days" "$(systemctl is-active idleo-keep-logs.timer || true)" active
kept() { [[ -n "$(find "/var/log/idleo/$1" -type f -size +0c -mmin -1440 -print -quit 2>/dev/null)" ]] && echo written; }
for _ in $(seq 24); do
  systemctl start idleo-keep-logs.service
  [[ -n "$(kept journal)" && -n "$(kept pods)" ]] && break
  sleep 5
done
check "the journal kept" "$(kept journal)" written
check "the pods' logs kept" "$(kept pods)" written
check "the kept logs' mode" "$(stat -c %a /var/log/idleo)" 700
check "the admin kubeconfig's mode" "$(stat -c %a /etc/rancher/k3s/k3s.yaml)" 600
check "the kernel's settings, the kubelet insisting" "$(sysctl -n vm.overcommit_memory kernel.panic kernel.panic_on_oops | paste -sd' ' -)" "1 10 1"
# What the API server was started with, as k3s logged it: kube-bench can't see k3s's own flags (ADR 0048).
flags="$(journalctl -u k3s --no-pager -o cat | grep -o 'Running kube-apiserver .*' | tail -1 || true)"
for flag in --anonymous-auth=false --authorization-mode=Node,RBAC --profiling=false \
  --audit-policy-file=/etc/rancher/k3s/audit-policy.yaml --admission-control-config-file=/etc/rancher/k3s/pod-security.yaml; do
  check "the API server's ${flag%%=*}" "$(grep -o -- "${flag%%=*}=[^ \"]*" <<<"$flags" | tail -1)" "$flag"
done
mkdir -p /run/sshd # which sshd wants to see even to print its settings; systemd makes it only while one runs
check "SSH by password" "$(/usr/sbin/sshd -T | sed -n 's/^passwordauthentication //p')" no

# A namespace that says nothing of its own is held to Pod Security "restricted".
namespace=idleo-server-check
trap 'kubectl delete namespace "$namespace" --ignore-not-found --wait=false >/dev/null 2>&1 || true' EXIT
kubectl create namespace "$namespace" --dry-run=client -o yaml | kubectl apply -f - >/dev/null
refused="$(kubectl -n "$namespace" run root --image=scratch --dry-run=server 2>&1 || true)"
check "a pod that asks for nothing safe" "$(grep -q 'violates PodSecurity "restricted' <<<"$refused" && echo refused)" refused

# A pod can't reach the cloud's metadata address from its first moment, with no network policy at all; the node can.
if kubectl get namespace kyverno >/dev/null 2>&1; then
  echo "server: the metadata address: the cluster admits only its own images now, so security-test.sh proves it (check 13)"
else
  until kubectl -n "$namespace" get serviceaccount default >/dev/null 2>&1; do sleep 1; done
  kubectl -n "$namespace" apply -f - >/dev/null <<'POD'
apiVersion: v1
kind: Pod
metadata:
  name: metadata
spec:
  restartPolicy: Never
  automountServiceAccountToken: false
  securityContext: { runAsNonRoot: true, runAsUser: 65532, seccompProfile: { type: RuntimeDefault } }
  containers:
    - name: probe
      image: docker.io/rancher/mirrored-library-busybox:1.37.0@sha256:101b4afd76732482eff9b95cae5f94bcf295e521fbec4e01b69c5421f3f3f3e5
      command: [sh, -c, "for i in 1 2 3; do nc -w 2 169.254.169.254 80 </dev/null && echo reached; done; echo done"]
      securityContext: { allowPrivilegeEscalation: false, readOnlyRootFilesystem: true, capabilities: { drop: [ALL] } }
POD
  kubectl -n "$namespace" wait pod/metadata --for=jsonpath='{.status.phase}'=Succeeded --timeout=180s >/dev/null || true
  check "a pod's tries at the metadata address" "$(kubectl -n "$namespace" logs metadata 2>/dev/null | sort -u | paste -sd' ' -)" "done"
  check "control: the node's own" \
    "$([[ "$(curl -s -o /dev/null -m 5 -w '%{http_code}' http://169.254.169.254/ || true)" != 000 ]] && echo answers)" answers
  dropped="$(nft -j list chain inet idleo forward | python3 -c '
import json, sys
print(sum(e["counter"]["packets"] for r in json.load(sys.stdin)["nftables"] for e in r.get("rule", {}).get("expr", []) if "counter" in e))')"
  check "its tries dropped by the node's firewall ($dropped packets)" "$( ((dropped > 0)) && echo dropped)" dropped
fi

((failures == 0)) || { echo "server: $failures failed"; exit 1; }
