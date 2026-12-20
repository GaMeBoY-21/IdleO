# Production's server as a DigitalOcean droplet in Bangalore, when IDLEO_SERVER_PROVIDER is digitalocean (ADR 0069, ADR 0080).

provider "digitalocean" {
  # No token is needed, or asked for, while the server is at AWS.
  token = var.digitalocean_token
}

resource "digitalocean_ssh_key" "operator" {
  count      = local.on_digitalocean
  name       = local.server_name
  public_key = var.ssh_public_key
}

resource "digitalocean_droplet" "production" {
  count  = local.on_digitalocean
  name   = local.server_name
  region = "blr1"
  size   = var.droplet_size
  image  = "ubuntu-24-04-x64"

  ssh_keys  = [digitalocean_ssh_key.operator[0].id]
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
  count       = local.on_digitalocean
  name        = "IdleO"
  purpose     = "Service or API"
  environment = "Production"
  resources   = [digitalocean_droplet.production[0].urn]
}
