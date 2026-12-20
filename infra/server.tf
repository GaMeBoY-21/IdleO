# Production's one server for the pilot (ADR 0069), which makes itself a hardened k3s server as it first boots
# (cloud-init.yaml.tftpl). Whose machine it is, is one setting (ADR 0080): aws.tf or digitalocean.tf makes it, never both.

locals {
  # The one place the provider is written. Anything but these two names fails the plan.
  provider        = regex("(?m)^IDLEO_SERVER_PROVIDER=(aws|digitalocean)$", file("${path.module}/../deploy/domain.env"))[0]
  on_aws          = local.provider == "aws" ? 1 : 0
  on_digitalocean = local.provider == "digitalocean" ? 1 : 0

  # Its name at the provider, its hostname, and its name on the private network (scripts/go-online/lib.sh).
  server_name = "idleo-production"
  # What the API's and the agents' DNS records point at.
  server_address = one(concat(aws_eip.production[*].public_ip, digitalocean_droplet.production[*].ipv4_address))

  k3s = "${path.module}/../deploy/k3s"

  # What the server is told as it's made. It holds no secret: anything on the server can read it back from the metadata
  # address for as long as it lives.
  user_data = templatefile("${path.module}/cloud-init.yaml.tftpl", {
    server_name   = local.server_name
    k3s_config    = file("${local.k3s}/server/config.yaml")
    sysctl        = file("${local.k3s}/server/sysctl.conf")
    traefik       = file("${local.k3s}/server/traefik.yaml")
    pod_security  = file("${local.k3s}/pod-security.yaml")
    audit_policy  = file("${local.k3s}/audit-policy.yaml")
    firewall      = file("${path.module}/server/idleo.nft")
    firewall_unit = file("${path.module}/server/idleo-firewall.service")
    sshd          = file("${path.module}/server/sshd.conf")
    set_up        = file("${path.module}/server/set-up.sh")
    keep_logs     = file("${path.module}/server/keep-logs.py")
    logs_unit     = file("${path.module}/server/idleo-keep-logs.service")
    logs_timer    = file("${path.module}/server/idleo-keep-logs.timer")
    journald      = file("${path.module}/server/journald.conf")
  })
}
