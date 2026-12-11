# What reaches the server at all, at DigitalOcean's edge (ADR 0069):
#   - the web ports, from Cloudflare's addresses alone, so nobody goes round its WAF or writes the header that says who
#     a caller is (deploy/clusters/production/idleo/values.yaml);
#   - the agents' port, from anywhere: their mutual TLS ends at the control plane (ADR 0010).
# SSH and the Kubernetes API are closed: an operator reaches them over the private network (docs/runbooks/going-online.md).

# Public, and the same for everyone.
data "cloudflare_ip_ranges" "edge" {}

resource "digitalocean_firewall" "production" {
  name        = "idleo-production"
  droplet_ids = [digitalocean_droplet.production.id]

  dynamic "inbound_rule" {
    for_each = ["80", "443"]
    content {
      protocol         = "tcp"
      port_range       = inbound_rule.value
      source_addresses = data.cloudflare_ip_ranges.edge.ipv4_cidrs
    }
  }

  inbound_rule {
    protocol         = "tcp"
    port_range       = "9443"
    source_addresses = ["0.0.0.0/0"]
  }

  # Only while the server joins the private network, and only to the machine setting it up (scripts/go-online/launch.sh).
  dynamic "inbound_rule" {
    for_each = length(var.setup_from) > 0 ? ["22"] : []
    content {
      protocol         = "tcp"
      port_range       = inbound_rule.value
      source_addresses = var.setup_from
    }
  }

  # Out: anywhere. What a pod may reach is the cluster's network policies' to say (ADR 0048).
  dynamic "outbound_rule" {
    for_each = ["tcp", "udp"]
    content {
      protocol              = outbound_rule.value
      port_range            = "1-65535"
      destination_addresses = ["0.0.0.0/0"]
    }
  }

  outbound_rule {
    protocol              = "icmp"
    destination_addresses = ["0.0.0.0/0"]
  }
}
