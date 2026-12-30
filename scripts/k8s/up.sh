#!/usr/bin/env bash
# The Mac's cluster (ADR 0045, 0046; docs/runbooks/kubernetes.md): what production runs, on this machine. A k3d cluster
# (k3s, pinned, one server node, a registry of its own) and the server's images built from this tree and pushed to it;
# then it prints the addresses. Two ways to run what's in it:
#
#   scripts/k8s/up.sh            plain Helm, for quick work: the local Secrets, cert-manager and the idleo chart with
#                                values-local.yaml, installed from this tree (again after a change: the images are
#                                rebuilt, the chart upgraded)
#   scripts/k8s/up.sh --gitops   as staging and production run: Flux, bootstrapped from this repository on GitHub at
#                                this commit (push the branch first), installs the infrastructure (cert-manager,
#                                Flagger, Prometheus) and the release; the chart and images are this tree's, pushed to
#                                the cluster's registry. Again after a change: what changed is released as a canary.
#   scripts/k8s/up.sh --load     plain Helm, in production's shape for the load test (values-load.yaml: three control
#                                planes, and only what the test uses; scripts/load/run.sh). LOAD_SERVER=<checkout>
#                                installs that checkout's control plane and chart instead of this tree's, over the
#                                same database (scripts/load/compare.sh: an older release on a newer schema, as ADR
#                                0046 promises)
#   scripts/k8s/up.sh --bare     only the cluster, its registry and this tree's control plane and chart in it, with the
#                                server's own ports inside (443 is this machine's 8443), and nothing installed: what
#                                scripts/go-online/rehearse.sh puts production's folder on
#   scripts/k8s/down.sh          delete it (needed to switch between the two)
#   scripts/k8s/status.sh        what's running, and its memory
#   scripts/k8s/smoke.sh         the proof that it works (either way)
#   scripts/k8s/canary-test.sh   the proof of the canaries (--gitops)
#
# The cluster uses about 4.4 of Docker Desktop's 7.75 GiB at rest (two control planes and two database instances,
# measured 2026-10-31), too much beside ./start.sh's stack, so this stops that stack first (./start.sh --stop; start it
# again after down.sh). Everything it keeps is under the gitignored private/k8s/.
set -euo pipefail
log() { printf 'k8s: %s\n' "$*"; }
fail() { printf 'k8s: FAIL: %s\n' "$*" >&2; exit 1; }
. "$(dirname "$0")/lib.sh"
cd "$k8s_root"
mkdir -p "$k8s_state/logs"
logs="$k8s_state/logs"
gitops=false
load=false
bare=false
case "${1:-}" in
  --gitops) gitops=true ;;
  --load) load=true ;;
  --bare) bare=true ;;
  "") ;;
  *) fail "usage: $0 [--gitops | --load | --bare]" ;;
esac
# This machine's ports, and the cluster's behind them: the same, but for --bare, whose ingress is the server's own.
traefik=deploy/k3s/local/traefik.yaml
published=("$https_port" "$plain_http_port" "$agents_port" "$sign_in_port" "$storage_port" "$mail_port")
if [[ "$bare" == true ]]; then
  traefik=deploy/k3s/server/traefik.yaml
  published=("$https_port:443" "$plain_http_port:80" "$agents_port:9443")
fi
# Where the server that's installed comes from: this tree, or with --load, LOAD_SERVER's.
server="$k8s_root"
if [[ -n "${LOAD_SERVER:-}" ]]; then
  [[ "$load" == true ]] || fail "LOAD_SERVER is for --load only"
  server="$(cd "$LOAD_SERVER" && pwd)" || fail "LOAD_SERVER ($LOAD_SERVER) isn't a folder"
fi

k8s_tools
command -v sops >/dev/null || fail "sops isn't installed (macOS: brew install sops age)"
if [[ "$gitops" == true ]]; then
  # Flux reads the commit from GitHub: it must be there, and what the cluster reads must be what's committed.
  commit="$(git rev-parse HEAD)"
  branch="${GITOPS_BRANCH:-$(git symbolic-ref --short -q HEAD || true)}"
  [[ -n "$branch" ]] || fail "HEAD isn't on a branch; check one out (or set GITOPS_BRANCH)"
  [[ -z "$(git status --porcelain -- deploy .sops.yaml templates/development.yaml control-plane/local-sign-in.json)" ]] ||
    fail "deploy/ has changes that aren't committed: Flux reads the cluster from GitHub, so commit and push them first"
  # On the branch, not necessarily its newest: Flux clones a pinned commit with the branch's whole history, so a push
  # during a run (a deploy commit, another change) doesn't fail it.
  git fetch --quiet "$flux_repository" "refs/heads/$branch" 2>/dev/null ||
    fail "$branch isn't on GitHub: push it first (Flux reads the cluster from there)"
  git merge-base --is-ancestor "$commit" FETCH_HEAD ||
    fail "this commit ($commit) isn't on $branch on GitHub: push it first (Flux reads the cluster from there)"
fi

if [[ -f private/local/control-plane.pid ]] && kill -0 "$(cat private/local/control-plane.pid)" 2>/dev/null; then
  log "stopping ./start.sh's stack first: it and the cluster don't fit in Docker's memory together"
  ./start.sh --stop >>"$logs/up.log" 2>&1 || fail "./start.sh --stop failed; see private/k8s/logs/up.log"
fi

# 1. The cluster: k3s pinned, one server, the registry, and this machine's ports. k3s's Traefik is configured as it
#    boots (deploy/k3s/local/traefik.yaml); the development services' names resolve inside it (dns.yaml).
if ! cluster_exists; then
  log "creating the k3d cluster $cluster (k3s ${k3s_image%%@*})"
  k3d registry list -o json 2>/dev/null | grep -q "\"name\":\"$registry_name\"" ||
    k3d registry create "${registry_name#k3d-}" --port "127.0.0.1:$registry_port" --image "$registry_image" \
      >>"$logs/up.log" 2>&1 ||
    fail "the registry couldn't be made; see private/k8s/logs/up.log"
  ports=()
  for port in "${published[@]}"; do
    ports+=(--port "127.0.0.1:${port%%:*}:${port##*:}@loadbalancer")
  done
  # As the server's k3s (deploy/k3s/server/config.yaml, ADR 0048): Secrets encrypted in the datastore, the API's audit
  # log, and Pod Security "restricted" for any namespace that doesn't say otherwise.
  server_args=()
  for arg in --secrets-encryption \
    --kube-apiserver-arg=admission-control-config-file=/etc/rancher/k3s/pod-security.yaml \
    --kube-apiserver-arg=audit-policy-file=/etc/rancher/k3s/audit-policy.yaml \
    --kube-apiserver-arg=audit-log-path=/var/lib/rancher/k3s/server/logs/audit.log \
    --kube-apiserver-arg=audit-log-maxsize=100 --kube-apiserver-arg=audit-log-maxbackup=100 \
    --kube-apiserver-arg=audit-log-maxage=180 --kube-apiserver-arg=audit-log-compress=true; do
    server_args+=(--k3s-arg "$arg@server:0")
  done
  k3d cluster create "$cluster" --image "$k3s_image" --servers 1 --agents 0 \
    --registry-use "$registry_name:$registry_port" "${ports[@]}" "${server_args[@]}" \
    --volume "$k8s_root/$traefik:/var/lib/rancher/k3s/server/manifests/traefik-config.yaml@server:0" \
    --volume "$k8s_root/deploy/k3s/pod-security.yaml:/etc/rancher/k3s/pod-security.yaml@server:0" \
    --volume "$k8s_root/deploy/k3s/audit-policy.yaml:/etc/rancher/k3s/audit-policy.yaml@server:0" \
    --kubeconfig-update-default=false --kubeconfig-switch-context=false --wait >>"$logs/up.log" 2>&1 ||
    fail "k3d couldn't create the cluster; see private/k8s/logs/up.log"
fi
k3d kubeconfig get "$cluster" >"$KUBECONFIG"
chmod 600 "$KUBECONFIG"
# One way at a time: Flux would fight a release plain Helm installed, and the other way round.
if kubectl get namespace flux-system >/dev/null 2>&1; then
  [[ "$gitops" == true ]] || fail "this cluster is run by Flux (up.sh --gitops): run down.sh first to use plain Helm"
elif [[ "$gitops" == true ]] && helm status idleo --namespace "$namespace" >/dev/null 2>&1; then
  fail "this cluster's release was installed by plain Helm (up.sh): run down.sh first to put it under Flux"
fi
kubectl apply -f deploy/k3s/local/dns.yaml >/dev/null
# CoreDNS reads the custom names only as it starts.
kubectl -n kube-system rollout restart deployment/coredns >/dev/null
kubectl -n kube-system rollout status deployment/coredns --timeout=120s >/dev/null

# 2. cert-manager, for the Gateway's certificate, and CloudNativePG with its backup plugin, for the database (under
#    Flux, the infrastructure has them). The operator's and plugin's charts and values are Flux's own
#    (deploy/infrastructure/base/cloudnative-pg.yaml), by the same digests.
if [[ "$gitops" == false && "$bare" == false ]]; then
  # The priority classes the chart's pods name, and IdleO's namespace with its Pod Security label (ADR 0048). Under
  # Flux the infrastructure and the release bring them, with Kyverno, the image policies and the other namespaces'
  # network policies, which plain Helm leaves out (the chart's own network policies it installs).
  kubectl apply --server-side -f deploy/infrastructure/base/priority-classes.yaml -f deploy/apps/idleo/namespace.yaml >/dev/null
  log "installing cert-manager $cert_manager_version"
  helm upgrade --install cert-manager oci://quay.io/jetstack/charts/cert-manager --version "$cert_manager_version" \
    --namespace cert-manager --create-namespace --set crds.enabled=true --wait --timeout 5m >>"$logs/up.log" 2>&1 ||
    fail "cert-manager didn't install; see private/k8s/logs/up.log"
  for release in cloudnative-pg plugin-barman-cloud; do
    log "installing $release"
    read -r name chart <<<"$(cnpg_release "$release" "$k8s_state/$release-values.yaml")"
    helm upgrade --install "$name" "$chart" --namespace cnpg-system --create-namespace \
      -f "$k8s_state/$release-values.yaml" --wait --timeout 5m >>"$logs/up.log" 2>&1 ||
      fail "$release didn't install; see private/k8s/logs/up.log"
  done
fi

# Whether the node takes new pods: a kubelet short of disk taints it, and every new pod then stays Pending. A CI runner's
# small disk is what the image builds fill (their layers are in the registry by then), so there they're cleared first.
node_can_take_pods() {
  if [[ -n "${CI:-}" ]]; then
    docker builder prune -af >>"$logs/up.log" 2>&1 || true
  fi
  kubectl wait --for=condition=Ready node --all --timeout=2m >/dev/null ||
    fail "the node isn't ready; kubectl describe nodes"
  kubectl wait --for=condition=DiskPressure=False node --all --timeout=3m >/dev/null ||
    fail "the node is short of disk, so it takes no new pods ($(df -h / | tail -n 1)); kubectl describe nodes"
}

# 3. The images, built from this tree for this machine and pushed to the cluster's registry, tagged with the commit
#    (and the time, when the tree has changes, so a rebuild always rolls out), each one's digest kept. The tag goes to
#    Helm as a string: a commit whose short id is all digits otherwise became a number, and an image name Kubernetes
#    couldn't parse.
tag="$(git -C "$server" rev-parse --short=12 HEAD)"
[[ -z "$(git -C "$server" status --porcelain)" ]] || tag="$tag-$(date +%Y%m%d%H%M%S)"
images=(control-plane web scanner)
[[ "$load" == false && "$bare" == false ]] || images=(control-plane)
for image in "${images[@]}"; do
  case "$image" in
    control-plane | web) context="$server" dockerfile="$server/$image/Dockerfile" ;;
    scanner) context=scanner dockerfile=scanner/Dockerfile ;;
  esac
  log "building idleo-$image"
  started=$SECONDS
  # On a runner, the control plane's build takes Maven's repository from GitHub's cache
  # (.github/actions/maven-repository) rather than asking Maven Central for all of it.
  seed=()
  [[ "$image" != control-plane || -z "${IDLEO_MAVEN_REPOSITORY:-}" ]] ||
    seed=(--build-context "maven-repository=$IDLEO_MAVEN_REPOSITORY")
  docker build -f "$dockerfile" -t "localhost:$registry_port/idleo-$image:$tag" ${seed[@]+"${seed[@]}"} \
    --build-arg VERSION="$tag" --build-arg REVISION="$(git -C "$server" rev-parse HEAD)" "$context" >"$logs/build-$image.log" 2>&1 ||
    fail "idleo-$image didn't build; see private/k8s/logs/build-$image.log"
  local_push "idleo-$image:$tag" >"$k8s_state/digest-$image" 2>>"$logs/build-$image.log" ||
    fail "idleo-$image couldn't be pushed; see private/k8s/logs/build-$image.log"
  log "  idleo-$image: $(docker image inspect "localhost:$registry_port/idleo-$image:$tag" --format '{{.Size}}' |
    awk '{printf "%.0f MB", $1 / 1000000}'), $((SECONDS - started)) s"
done

if [[ "$bare" == true ]]; then
  local_chart "$tag" >"$k8s_state/digest-chart" || fail "the chart couldn't be published to the cluster's registry"
  log "the cluster is up with this tree's control plane and chart in its registry, and nothing installed"
  exit 0
fi

if [[ "$gitops" == false ]]; then
  # 4. The Secrets and development settings.
  scripts/k8s/secrets.sh
  # A server refuses a catalog with a field it doesn't know, so another checkout's server (LOAD_SERVER) gets its own.
  if [[ "$server" != "$k8s_root" ]]; then
    kubectl create configmap idleo-development-catalog --namespace "$namespace" \
      --from-file=development.yaml="$server/templates/development.yaml" --dry-run=client -o yaml |
      kubectl apply -f - >/dev/null
  fi

  # 5. The chart. Helm waits for the migration Job (a hook); the rollouts are waited for after.
  log "installing the idleo chart ($tag)"
  values=(-f "$server/deploy/helm/idleo/values-local.yaml")
  if [[ "$load" == true ]]; then
    values+=(-f "$server/deploy/helm/idleo/values-load.yaml")
    # LOAD_POOLER=on or off, to compare them; otherwise as the chart, and so production, has it.
    case "${LOAD_POOLER:-chart}" in
      on) values+=(--set database.pooler.enabled=true) ;;
      off) values+=(--set database.pooler.enabled=false) ;;
    esac
  fi
  # Settings of your own on top, for a drill: a values file.
  [[ -z "${IDLEO_VALUES:-}" ]] || values+=(-f "$IDLEO_VALUES")
  helm upgrade --install idleo "$server/deploy/helm/idleo" --namespace "$namespace" "${values[@]}" \
    --set-string images.tag="$tag" --timeout 15m >>"$logs/up.log" 2>&1 ||
    fail "the chart didn't install; see private/k8s/logs/up.log and kubectl -n $namespace get pods"
  control_plane=deployment/idleo-control-plane
else
  # 4. The chart, packaged from this tree and pushed beside the images.
  scripts/k8s/secrets.sh --files
  chart_digest="$(local_chart "$tag")" || fail "the chart couldn't be published to the cluster's registry"
  log "the chart: idleo $chart_version-$tag"

  # 5. Flux, then what it reads: the local age key (sops-age), the commit to follow and the build to release.
  log "bootstrapping Flux ${flux_version} from $flux_repository at $branch ($commit)"
  node_can_take_pods
  kubectl apply --server-side --force-conflicts -k deploy/flux >>"$logs/up.log" 2>&1 ||
    fail "Flux's components didn't apply; see private/k8s/logs/up.log"
  kubectl -n flux-system wait --for=condition=Available deployment --all --timeout=5m >/dev/null || {
    kubectl -n flux-system get events --sort-by=.lastTimestamp >>"$logs/up.log" 2>&1 || true
    fail "Flux's controllers aren't ready; events in private/k8s/logs/up.log, and kubectl -n flux-system get pods"
  }
  apply() { kubectl create "$@" --dry-run=client -o yaml | kubectl apply -f - >/dev/null; }
  apply secret generic sops-age --namespace flux-system --from-file=age.agekey="$SOPS_AGE_KEY_FILE"
  apply configmap local-source --namespace flux-system --from-literal=GIT_BRANCH="$branch" --from-literal=GIT_COMMIT="$commit"
  release_settings "$tag" "$chart_digest"
  # The sync itself, as Flux will keep it from then on.
  sed -e "s|\${GIT_BRANCH}|$branch|" -e "s|\${GIT_COMMIT}|$commit|" deploy/clusters/local/flux-system/sync.yaml |
    kubectl apply -f - >/dev/null
  flux_reconcile
  log "waiting for Flux: the infrastructure, then the release (its migration Job, then the control plane)"
  for kustomization in flux-system infrastructure idleo; do
    flux_ready "$kustomization" 1800 || fail "Flux's $kustomization isn't ready: kubectl -n flux-system describe kustomization $kustomization"
  done
  control_plane=deployment/idleo-control-plane-primary
fi

kubectl -n "$namespace" wait cluster/idleo-database --for=condition=Ready --timeout=10m >/dev/null ||
  fail "the database isn't ready; kubectl -n $namespace describe cluster idleo-database says why"
workloads=(statefulset/idleo-valkey "$control_plane" deployment/idleo-sign-in deployment/idleo-storage deployment/idleo-mail)
[[ "$load" == true ]] || workloads+=(deployment/idleo-web deployment/idleo-scanner)
for workload in "${workloads[@]}"; do
  kubectl -n "$namespace" rollout status "$workload" --timeout=10m >/dev/null || {
    # A run in CI leaves only these files behind: why it isn't ready goes into them.
    {
      kubectl -n "$namespace" get pods -o wide
      kubectl -n "$namespace" describe "$workload"
      for pod in $(kubectl -n "$namespace" get pods -o name | grep "/${workload#*/}-"); do
        echo "== $pod"
        kubectl -n "$namespace" describe "$pod"
        kubectl -n "$namespace" logs "$pod" --all-containers --tail=200
        kubectl -n "$namespace" logs "$pod" --all-containers --previous --tail=200
      done
    } >>"$logs/up.log" 2>&1 || true
    fail "$workload isn't ready; see private/k8s/logs/up.log, or kubectl -n $namespace describe $workload"
  }
done
kubectl -n "$namespace" wait certificate/idleo-tls --for=condition=Ready --timeout=120s >/dev/null ||
  fail "the Gateway's certificate wasn't issued; kubectl -n $namespace describe certificate idleo-tls"

cat <<TEXT

  The cluster is up (images $tag$([[ "$gitops" == true ]] && echo ", under Flux at ${commit:0:12}")). Its certificates
  come from private/k8s/ca/ca.pem: trust it to open the pages without a warning (docs/runbooks/kubernetes.md), or use
  curl --cacert private/k8s/ca/ca.pem.

  Website        $site_url/
  App            $app_url/
  Host site      $host_url/
  Admin site     $admin_url/admin/
  API            $api_url/  (readiness: $api_url/actuator/health/readiness)
  Agents         localhost:$agents_port (gRPC, mutual TLS to the control plane)
  Sign-in        $sign_in_url  (development)
  Storage        http://storage.idleo.localhost:$storage_port  (development)
  Mail           http://localhost:$mail_port  (development)

  kubectl        export KUBECONFIG=private/k8s/kubeconfig
  Status         scripts/k8s/status.sh       Proof   scripts/k8s/smoke.sh       Stop   scripts/k8s/down.sh
TEXT
