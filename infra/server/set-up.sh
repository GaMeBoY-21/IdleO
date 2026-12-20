#!/usr/bin/env bash
# Makes the machine production's k3s server (ADR 0069), as it first boots: cloud-init (../cloud-init.yaml.tftpl) has already
# put k3s's configuration in place, so k3s never runs a moment without it. It is told no secret, and asks for none. It may run
# again: everything in it is the same the second time.
set -euo pipefail

k3s_version=v1.36.4+k3s1
k3s_sha256=835873f37245fc615f547a2fe2af9402a347875f13fa64a1f136de644955ea3f
k3s_install_sha256=46177d4c99440b4c0311b67233823a8e8a2fc09693f6c89af1a7161e152fbfad
tailscale_version=1.106.4
tailscale_key=2596A99EAAB33821893C0A79458CA832957F5868

fetch() { curl --fail --silent --show-error --location --retry 5 --retry-all-errors --output "$2" "$1"; }

# The kernel as the kubelet insists on it (protect-kernel-defaults), and the node's own firewall, before k3s.
sysctl --quiet -p /etc/sysctl.d/90-kubelet.conf
systemctl daemon-reload
systemctl enable --now idleo-firewall.service
# The system and access logs, kept 180 days from the first boot (keep-logs.py), the journal on disk until they're copied.
systemctl restart systemd-journald.service
systemctl enable --now idleo-keep-logs.timer

# The other ways in that Canonical's image for AWS comes with (ADR 0080), which nothing here uses: Session Manager's agent
# and EC2 Instance Connect's keys. Elsewhere there's nothing to take away.
if command -v snap >/dev/null && snap list amazon-ssm-agent >/dev/null 2>&1; then snap remove --purge amazon-ssm-agent; fi
if dpkg-query -W ec2-instance-connect >/dev/null 2>&1; then
  DEBIAN_FRONTEND=noninteractive apt-get purge -y -qq ec2-instance-connect
  systemctl daemon-reload
  systemctl try-restart ssh.service
fi

# k3s itself, checked against the release's own checksums; its installer only writes the service.
download="$(mktemp -d)"
trap 'rm -rf "$download"' EXIT
release="${k3s_version/+/%2B}"
fetch "https://github.com/k3s-io/k3s/releases/download/$release/k3s" "$download/k3s"
fetch "https://raw.githubusercontent.com/k3s-io/k3s/$release/install.sh" "$download/install.sh"
sha256sum --check --quiet <<SUMS
$k3s_sha256  $download/k3s
$k3s_install_sha256  $download/install.sh
SUMS
install -m 0755 "$download/k3s" /usr/local/bin/k3s
INSTALL_K3S_SKIP_DOWNLOAD=true INSTALL_K3S_EXEC=server sh "$download/install.sh"

# Tailscale, the private network SSH comes in by, from its own signed packages. It joins nothing yet: the operator signs
# it in (scripts/go-online/launch.sh).
fetch https://pkgs.tailscale.com/stable/ubuntu/noble.noarmor.gpg "$download/tailscale.gpg"
gpg --show-keys --with-colons "$download/tailscale.gpg" | grep -q "^fpr:::::::::$tailscale_key:" ||
  { echo "set-up: Tailscale's signing key isn't the one it should be" >&2; exit 1; }
install -m 0644 "$download/tailscale.gpg" /usr/share/keyrings/tailscale-archive-keyring.gpg
echo 'deb [signed-by=/usr/share/keyrings/tailscale-archive-keyring.gpg] https://pkgs.tailscale.com/stable/ubuntu noble main' \
  >/etc/apt/sources.list.d/tailscale.list
apt-get update -qq
DEBIAN_FRONTEND=noninteractive apt-get install -y -qq "tailscale=$tailscale_version"
systemctl enable --now tailscaled.service

# Ready: the API answers, and the node takes pods.
until /usr/local/bin/k3s kubectl wait node --all --for=condition=Ready --timeout=30s >/dev/null 2>&1; do sleep 5; done
touch /etc/idleo/set-up-finished
