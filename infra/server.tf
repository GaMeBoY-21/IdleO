# Production's one server for the pilot (ADR 0069): a DigitalOcean droplet in Bangalore, which makes itself a hardened
# k3s server as it first boots (cloud-init.yaml.tftpl).

locals {
  k3s = "${path.module}/../deploy/k3s"

  # What the server is told as it's made. It holds no secret: anything on the server can read it back from the metadata
  # address for as long as the droplet lives.
  user_data = templatefile("${path.module}/cloud-init.yaml.tftpl", {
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

resource "digitalocean_ssh_key" "operator" {
  name       = "idleo-production"
  public_key = var.ssh_public_key
}

resource "digitalocean_droplet" "production" {
  name   = "idleo-production"
  region = "blr1"
  size   = var.droplet_size
  image  = "ubuntu-24-04-x64"

  ssh_keys  = [digitalocean_ssh_key.operator.id]
  user_data = local.user_data

  # IPv4 only: the firewall, the pods' network policies and the certificate's DNS records are all written for it.
  ipv6 = false
  # DigitalOcean's agents aren't needed: Grafana Cloud watches the server, and their web console needs SSH open to them.
  droplet_agent = false
  monitoring    = false

  lifecycle {
    # It holds the database: never destroyed or made again by an apply. A change to what it's told as it's made doesn't
    # reach a server that is already running (docs/runbooks/going-online.md, "Changing the server").
    prevent_destroy = true
    ignore_changes  = [user_data, ssh_keys, image]
  }
}

resource "digitalocean_project" "production" {
  name        = "IdleO"
  purpose     = "Service or API"
  environment = "Production"
  resources   = [digitalocean_droplet.production.urn]
}
