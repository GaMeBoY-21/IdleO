# What reaches the server at all, at its provider's edge (ADR 0069), the same at each:
#   - the web ports, from Cloudflare's addresses alone, so nobody goes round its WAF or writes the header that says who
#     a caller is (deploy/clusters/production/idleo/values.yaml);
#   - the agents' port, from anywhere: their mutual TLS ends at the control plane (ADR 0010).
# SSH and the Kubernetes API are closed: an operator reaches them over the private network (docs/runbooks/going-online.md).

# Public, and the same for everyone.
data "cloudflare_ip_ranges" "edge" {}

# At AWS. A security group lets in only what it lists and forgets no rule added by hand: the next apply takes it away.
resource "aws_security_group" "production" {
  count       = local.on_aws
  name        = local.server_name
  description = "The web from Cloudflare, the agents from anywhere, nothing else"
  vpc_id      = aws_vpc.production[0].id
  tags        = { Name = local.server_name }

  dynamic "ingress" {
    for_each = [80, 443]
    content {
      description = "The web, from Cloudflare alone"
      protocol    = "tcp"
      from_port   = ingress.value
      to_port     = ingress.value
      cidr_blocks = data.cloudflare_ip_ranges.edge.ipv4_cidrs
    }
  }

  ingress {
    description = "The agents, whose mutual TLS ends at the control plane"
    protocol    = "tcp"
    from_port   = 9443
    to_port     = 9443
    cidr_blocks = ["0.0.0.0/0"]
  }

  # Only while the server joins the private network, and only to the machine setting it up (scripts/go-online/launch.sh).
  dynamic "ingress" {
    for_each = length(var.setup_from) > 0 ? [22] : []
    content {
      description = "Setting up, from one address, for a few minutes"
      protocol    = "tcp"
      from_port   = ingress.value
      to_port     = ingress.value
      cidr_blocks = var.setup_from
    }
  }

  # Out: anywhere. What a pod may reach is the cluster's network policies' to say (ADR 0048).
  egress {
    description = "Out, anywhere"
    protocol    = "-1"
    from_port   = 0
    to_port     = 0
    cidr_blocks = ["0.0.0.0/0"]
  }
}

# At DigitalOcean.
resource "digitalocean_firewall" "production" {
  count       = local.on_digitalocean
  name        = local.server_name
  droplet_ids = [digitalocean_droplet.production[0].id]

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
