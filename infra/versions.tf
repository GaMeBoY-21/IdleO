# OpenTofu's version and its two providers (ADR 0069). infra/README.md says how to run it: always through
# scripts/go-online/tofu.sh, which pins OpenTofu itself.
terraform {
  required_version = "~> 1.13.0"

  required_providers {
    cloudflare = {
      source  = "cloudflare/cloudflare"
      version = "5.30.0"
    }
    digitalocean = {
      source  = "digitalocean/digitalocean"
      version = "2.111.0"
    }
  }

  # The state and every plan hold the R2 tokens' values, so both are only ever written encrypted: with no passphrase
  # OpenTofu refuses to run rather than write one plain. The state is a file in the gitignored private/go-online/.
  encryption {
    key_provider "pbkdf2" "passphrase" {
      passphrase = var.state_passphrase
    }
    method "aes_gcm" "state" {
      keys = key_provider.pbkdf2.passphrase
    }
    state {
      method   = method.aes_gcm.state
      enforced = true
    }
    plan {
      method   = method.aes_gcm.state
      enforced = true
    }
  }

  backend "local" {}
}

provider "digitalocean" {
  token = var.digitalocean_token
}

provider "cloudflare" {
  api_token = var.cloudflare_api_token
}
