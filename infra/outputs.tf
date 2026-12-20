# What scripts/go-online/launch.sh reads after an apply.

output "domain" {
  value = local.domain
}

output "provider" {
  description = "Whose server it is (deploy/domain.env)"
  value       = local.provider
}

output "server_address" {
  description = "The server's public address, which deploy/clusters/production/server.env holds"
  value       = local.server_address
}

output "r2" {
  description = "R2's address, its buckets, and each token's S3 key (its id, and the SHA-256 of its value)"
  sensitive   = true
  value = {
    endpoint = "https://${var.cloudflare_account_id}.r2.cloudflarestorage.com"
    buckets  = local.buckets
    keys = { for name, token in cloudflare_account_token.bucket : name => {
      access_key_id     = token.id
      secret_access_key = sha256(token.value)
    } }
    agents_keys_token = cloudflare_account_token.agents_keys.value
  }
}

output "pages_token" {
  sensitive = true
  value     = cloudflare_account_token.pages.value
}
