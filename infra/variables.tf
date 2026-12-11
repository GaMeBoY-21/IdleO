variable "digitalocean_token" {
  description = "DigitalOcean's API token (docs/runbooks/going-online.md has its scopes)"
  type        = string
  sensitive   = true
}

variable "cloudflare_api_token" {
  description = "Cloudflare's API token (docs/runbooks/going-online.md has its permissions)"
  type        = string
  sensitive   = true
}

variable "cloudflare_account_id" {
  description = "The Cloudflare account the zone and R2 are in"
  type        = string
}

variable "cloudflare_zone_id" {
  description = "The domain's zone at Cloudflare"
  type        = string
}

variable "state_passphrase" {
  description = "What the state and plans are encrypted with: 16 characters or more"
  type        = string
  sensitive   = true
}

variable "ssh_public_key" {
  description = "The public half of the key that signs in to the server, over the private network only"
  type        = string
}

variable "setup_from" {
  description = "Addresses (as /32s) SSH is open to while the server joins the private network; empty at any other time"
  type        = list(string)
  default     = []

  validation {
    condition     = alltrue([for address in var.setup_from : endswith(address, "/32") && can(cidrhost(address, 0))])
    error_message = "Each must be one IPv4 address ending in /32: SSH is never opened to a range."
  }
}

# The smallest droplet that holds the measured peak, 5.3 GiB, with 30% to spare, 6.9 GiB (docs/reference/capacity.md):
# 4 vCPU and 8 GB (ADR 0069).
variable "droplet_size" {
  description = "The droplet's size"
  type        = string
  default     = "s-4vcpu-8gb"
}

# Cloudflare names a token's permissions by ids, which scripts/go-online/cloudflare.py reads from the account by name.
variable "token_permissions" {
  description = "The ids of the permissions the tokens in r2.tf and pages.tf are given"
  type = object({
    r2_bucket_write = string
    r2_bucket_read  = string
    r2_write        = string
    pages_write     = string
  })
}

locals {
  # The one place the domain is written (ADR 0069).
  domain = regex("(?m)^IDLEO_DOMAIN=([a-z0-9.-]+)$", file("${path.module}/../deploy/domain.env"))[0]
}
