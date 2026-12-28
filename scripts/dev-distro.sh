#!/usr/bin/env bash
# Runs our sealed Linux image (agent/distro/, ADR 0035) as a container on this Mac, as the stand-in for a laptop's WSL space:
# the same recipe, with systemd as PID 1 and inside it containerd, nerdctl, nftables, loop devices and idleo-runner, started by
# the same units as on the laptop. The agent reaches its runner through `docker exec -i <name> idleo-runner attach`
# (`idleo-agent run --container-runner docker:<name>`).
#
# It is the image built for linux/arm64 (`scripts/build-distro.sh --dev`), not amd64: Docker Desktop runs amd64 containers
# under Rosetta, where a container can't run a container (runc's seccomp filter and its read-only mounts need syscalls Rosetta
# doesn't translate, and systemd can't start a service), so the sandbox could not be exercised at all. The recipe, the runner
# and the rules are the same; the laptop day proves the amd64 build and the GPU. Jobs are CPU-only, and arm64 images.
#
# FOR TESTS AND LOCAL DEVELOPMENT ONLY. It is never shipped: the container is privileged (it must be, to run a container
# runtime, loop devices and firewall rules inside, as WSL does), and it carries the development marker
# (/etc/idleo/development), which lets a job run without a GPU and a registry be reached without TLS. A release
# distribution has neither.
#
#   scripts/dev-distro.sh up [--registry HOST:PORT]   start it (or leave it running), wait until the runner answers
#   scripts/dev-distro.sh down [--purge]              remove it; --purge also removes the image cache and the volumes
#   scripts/dev-distro.sh status                      is it up, and is the runner answering?
#   scripts/dev-distro.sh stop-distro                 stop the services inside, as the agent's idle shutdown stops the laptop's
#   scripts/dev-distro.sh start-distro                start them again, waiting until the runner answers (a cold start, for timing)
#   scripts/dev-distro.sh refresh-runner              rebuild just idleo-runner from the source here and put it in the running
#                                                     distribution, then restart it (a quick loop while changing it)
#   scripts/dev-distro.sh exec -- COMMAND...          run a command inside, as root
#
# Its state (`/var/lib/idleo`, where the runner keeps scratch disks) is an ext4 image, `/var/lib/idleo-disk/state.img` on a
# volume, loop-mounted before the runner starts: the stand-in for a laptop's WSL virtual disk (ext4.vhdx), which an owner
# could copy, so a test can scan it whole for anything of a renter's left in the clear (hostile test 15, ADR 0038).
#
# The development registry (control-plane/compose.yaml's `registry`) is reached by its logical name, registry.idleo.test:5000,
# which the runner maps to the real address from the marker's `registry=` line; --registry says which (default
# host.docker.internal:5000, the registry compose publishes on this Mac). The marker also sends the runner's storage requests
# for `localhost` (the stack's address for object storage) to host.docker.internal, which is this Mac from inside.
set -euo pipefail

cd "$(dirname "$0")/.."
root="$(pwd)"
name="${IDLEO_DEV_DISTRO:-idleo-dev-distro}"
version="$(tr -d '[:space:]' <agent/distro/VERSION)"
image="idleo-distro-dev:$version"
registry="host.docker.internal:5000"
volumes=("$name-containerd:/var/lib/containerd" "$name-disk:/var/lib/idleo-disk" "$name-nerdctl:/var/lib/nerdctl" "$name-cni:/var/lib/cni")
# The stand-in virtual disk's size: sparse, so it takes only what's written.
state_disk_size="64G"

die() { echo "dev-distro: $*" >&2; exit 1; }
inside() { docker exec "$name" "$@"; }
running() { [[ "$(docker inspect -f '{{.State.Running}}' "$name" 2>/dev/null || true)" == true ]]; }
# A hello over the real transport: a stale socket file isn't an answer.
answers() { inside bash -c 'printf "%s\n" "{\"v\":1,\"request\":{\"id\":1,\"req\":{\"type\":\"hello\"}}}" | timeout 4 /usr/local/bin/idleo-runner attach 2>/dev/null | head -1 | grep -q "\"hello\""' >/dev/null 2>&1; }

command -v docker >/dev/null || die "Docker isn't installed"
docker info >/dev/null 2>&1 || die "Docker isn't running"
cmd="${1:-}"
[[ -n "$cmd" ]] && shift

case "$cmd" in
  up)
    while (($# > 0)); do
      case "$1" in
        --registry) registry="$2"; shift ;;
        *) die "unknown option $1" ;;
      esac
      shift
    done
    docker image inspect "$image" >/dev/null 2>&1 || die "$image isn't built: run scripts/build-distro.sh --dev first"
    created=false
    if ! running; then
      created=true
      docker rm -f "$name" >/dev/null 2>&1 || true
      mounts=()
      for volume in "${volumes[@]}"; do mounts+=(-v "$volume"); done
      docker create --name "$name" --privileged -e container=docker --tmpfs /run --tmpfs /run/lock \
        --add-host host.docker.internal:host-gateway --stop-signal SIGRTMIN+3 \
        "${mounts[@]}" --entrypoint /lib/systemd/systemd "$image" >/dev/null
      # The development marker, with where the logical registry name points, there before the runner first starts: these are
      # private addresses, and the wall round the distribution lets its services reach only what the marker names (ADR 0089).
      marker="$(mktemp -d)"
      mkdir "$marker/idleo"
      printf 'registry=%s\nlocalhost=host.docker.internal\n' "$registry" >"$marker/idleo/development"
      docker cp -q "$marker/idleo" "$name:/etc/"
      rm -rf "$marker"
      docker start "$name" >/dev/null
    fi
    # systemd first: it hands the cgroup controllers (pids, memory, cpu) to its services while it boots, and it can't while a
    # `docker exec` process sits in the container's root cgroup, so nothing runs in the container until it has settled
    # (without them no container can start: runc can't write pids.max).
    if $created; then
      sleep 3
      for _ in $(seq 1 60); do
        state="$(inside systemctl is-system-running 2>/dev/null || true)"
        [[ "$state" == running || "$state" == degraded ]] && break
        sleep 1
      done
    fi
    # Started before with another registry: the marker says the new one, and the runner's next check lets it through.
    inside bash -c "grep -qx 'registry=$registry' /etc/idleo/development ||
      printf 'registry=%s\nlocalhost=host.docker.internal\n' '$registry' >/etc/idleo/development"
    # The state disk, mounted under the runner (which systemd started at boot, on the image's own folder): stopped, the disk
    # mounted, and started again, so every scratch disk it makes is on the image.
    inside bash -c "set -e
      if ! mountpoint -q /var/lib/idleo; then
        systemctl stop idleo-runner.service
        [ -f /var/lib/idleo-disk/state.img ] || { truncate -s $state_disk_size /var/lib/idleo-disk/state.img
          mkfs.ext4 -q -F -m 0 -L idleo-state -E lazy_itable_init=1,lazy_journal_init=1,nodiscard /var/lib/idleo-disk/state.img; }
        mount -o loop /var/lib/idleo-disk/state.img /var/lib/idleo
        systemctl start idleo-runner.service
      fi"
    started=$SECONDS
    for _ in $(seq 1 180); do
      answers && break
      sleep 1
    done
    answers || { docker logs --tail 40 "$name" >&2 || true; die "the runner didn't come up in 3 minutes"; }
    # A developer's network may not let public DNS through (a campus or office Wi-Fi), and then every job's name look-up fails and
    # the hostile tests can't tell a blocked name from a broken network. When neither public resolver answers from here, the
    # runner's forwarder is told (a development-only marker line) to ask the resolver this distribution itself was given.
    # After the runner answers, not before: a `docker exec` process sitting in the container's root cgroup while systemd boots
    # keeps systemd from enabling the cgroup controllers for the services (no pids.max, and no container can start).
    if ! inside bash -c 'timeout 3 bash -c "exec 3<>/dev/tcp/1.1.1.1/53" || timeout 3 bash -c "exec 3<>/dev/tcp/8.8.8.8/53"' 2>/dev/null; then
      upstream="$(inside awk '/^nameserver/ && $2 ~ /^[0-9.]+$/ {print $2; exit}' /etc/resolv.conf)"
      if [[ -n "$upstream" ]]; then
        inside bash -c "echo dns-upstream=$upstream >>/etc/idleo/development"
        echo "dev-distro: public DNS isn't reachable from here, so names are looked up through $upstream"
      fi
    fi
    echo "dev-distro: $name is up (runner answering after $((SECONDS - started)) s); agent: --container-runner docker:$name"
    ;;
  down)
    docker rm -f "$name" >/dev/null 2>&1 || true
    if [[ "${1:-}" == "--purge" ]]; then
      for volume in "${volumes[@]}"; do docker volume rm "${volume%%:*}" >/dev/null 2>&1 || true; done
    fi
    echo "dev-distro: $name removed"
    ;;
  status)
    running || { echo "dev-distro: $name is not running"; exit 1; }
    answers && echo "dev-distro: $name is up and its runner answers" || { echo "dev-distro: $name is up but its runner doesn't answer"; exit 1; }
    ;;
  stop-distro)
    running || die "$name isn't running"
    inside systemctl stop idleo-runner.service containerd.service
    answers && die "the runner is still answering"
    echo "dev-distro: the services inside $name are stopped"
    ;;
  start-distro)
    running || die "$name isn't running"
    started=$SECONDS
    inside systemctl start idleo-runner.service
    for _ in $(seq 1 600); do answers && break; sleep 0.2; done
    answers || die "the runner didn't come back"
    echo "dev-distro: the services inside $name are up after $((SECONDS - started)) s"
    ;;
  refresh-runner)
    running || die "$name isn't running"
    context="$(mktemp -d)"
    trap 'rm -rf "$context"' EXIT
    mkdir -p "$context/agent" "$context/proto" "$context/api"
    cp "$root/api/internet-sites.json" "$context/api/"
    rsync -a --exclude target --exclude .git "$root/agent/" "$context/agent/"
    rsync -a --exclude .git "$root/proto/" "$context/proto/"
    cp agent/distro/Dockerfile "$context/Dockerfile"
    docker buildx build --progress=plain --target runner-binary --output "type=local,dest=$context/out" "$context" \
      --build-arg RUNNER_BUILD=cached --build-arg "SOURCE_TREE=$(printf '%s' "$root" | shasum -a 256 | cut -c1-16)" \
      >"$context/build.log" 2>&1 || { tail -40 "$context/build.log" >&2; die "the runner didn't build"; }
    docker cp "$context/out/idleo-runner" "$name:/usr/local/bin/idleo-runner.new"
    # The abuse blocklist the runner starts from (ADR 0038), signed, and the key that checks it; an older development image
    # doesn't carry them.
    scripts/release/sign-distro-blocklist.sh "$context/list"
    for file in blocklist.json blocklist.json.sig release.pub; do
      docker cp "$context/list/$file" "$name:/usr/local/share/idleo/$file"
    done
    inside bash -c 'systemctl stop idleo-runner.service; mv /usr/local/bin/idleo-runner.new /usr/local/bin/idleo-runner; systemctl start idleo-runner.service'
    for _ in $(seq 1 300); do answers && break; sleep 0.2; done
    answers || die "the runner didn't come back"
    echo "dev-distro: idleo-runner replaced and answering"
    ;;
  exec)
    [[ "${1:-}" == "--" ]] && shift
    running || die "$name isn't running"
    exec docker exec -i "$name" "$@"
    ;;
  *)
    sed -n '2,/^set -euo/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//' >&2
    exit 2
    ;;
esac
