# Only the chosen provider's keys are needed (IDLEO_SERVER_PROVIDER, deploy/domain.env): scripts/go-online/tofu.sh gives
# them, and stops if they're missing.
variable "aws_access_key_id" {
  description = "The access key of the IAM user idleo-opentofu, which has aws-policy.json and nothing else"
  type        = string
  sensitive   = true
  default     = ""
}

variable "aws_secret_access_key" {
  description = "Its secret"
  type        = string
  sensitive   = true
  default     = ""
}

variable "alerts_to" {
  description = "Who AWS emails as its credit is used up (ALERTS_TO in the keys file)"
  type        = string
  default     = ""
}

variable "digitalocean_token" {
  description = "DigitalOcean's API token (docs/runbooks/going-online.md has its scopes)"
  type        = string
  sensitive   = true
  default     = ""
}

variable "made_up_keys" {
  description = "Set by scripts/go-online/tofu.sh check alone: plan without asking AWS anything"
  type        = bool
  default     = false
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

# The cheapest x86 server in Mumbai that fits (ADR 0080): the measured memory at its peak, 5.3 GiB, with 30% to spare,
# 6.9 GiB; the CPU production's pods reserve, 2.3 at rest and 2.8 during a release, which leaves pods unscheduled on 2
# vCPU; and no CPU credits to run out of. 4 vCPU and 8 GiB. Changing it stops the server for a few minutes.
variable "aws_instance_type" {
  description = "The EC2 instance's type"
  type        = string
  default     = "c6a.xlarge"
}

# A year of production (ADR 0080): the database's three copies, its backups' working space, images and 180 days of logs,
# under the 80% at which DiskFilling pages. It can grow while the server runs, and never shrink.
variable "aws_disk_gb" {
  description = "The EC2 instance's disk, in GB"
  type        = number
  default     = 100
}

# The smallest droplet that fits the same (ADR 0069): 4 vCPU and 8 GB.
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
