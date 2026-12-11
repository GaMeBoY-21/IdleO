# Production's files in R2: a bucket for each kind, and a token for each thing that reads or writes one, good for that
# bucket and nothing else (docs/runbooks/object-storage.md, backups.md, audit-chain.md).

locals {
  buckets = {
    sessions = "idleo-production-sessions"
    backups  = "idleo-production-backups"
    audit    = "idleo-production-audit"
    releases = "idleo-production-releases"
  }

  bucket_tokens = {
    sessions      = { bucket = "sessions", permission = var.token_permissions.r2_bucket_write }
    backups       = { bucket = "backups", permission = var.token_permissions.r2_bucket_write }
    backups-read  = { bucket = "backups", permission = var.token_permissions.r2_bucket_read }
    audit         = { bucket = "audit", permission = var.token_permissions.r2_bucket_write }
    releases      = { bucket = "releases", permission = var.token_permissions.r2_bucket_write }
    releases-read = { bucket = "releases", permission = var.token_permissions.r2_bucket_read }
  }
}

resource "cloudflare_r2_bucket" "production" {
  for_each = local.buckets

  account_id = var.cloudflare_account_id
  name       = each.value
  location   = "apac"

  lifecycle {
    prevent_destroy = true
  }
}

# The renter app and the host site upload straight to it, and read each part's ETag.
resource "cloudflare_r2_bucket_cors" "sessions" {
  account_id  = var.cloudflare_account_id
  bucket_name = cloudflare_r2_bucket.production["sessions"].name
  rules = [{
    allowed = {
      origins = ["https://app.${local.domain}", "https://host.${local.domain}"]
      methods = ["PUT", "GET", "HEAD"]
      headers = ["content-type"]
    }
    expose_headers  = ["ETag"]
    max_age_seconds = 3600
  }]
}

# An upload nobody finished is given up after 2 days (the control plane gives up its own after 1). Deleting everything
# else is the control plane's: it alone knows what a session still uses.
resource "cloudflare_r2_bucket_lifecycle" "sessions" {
  account_id  = var.cloudflare_account_id
  bucket_name = cloudflare_r2_bucket.production["sessions"].name
  rules = [{
    id         = "unfinished-uploads"
    enabled    = true
    conditions = { prefix = "" }
    abort_multipart_uploads_transition = {
      condition = { type = "Age", max_age = 172800 }
    }
  }]
}

# Each day of the audit log, once written, can't be replaced or deleted for 8 years (legal.retention.audit-log).
resource "cloudflare_r2_bucket_lock" "audit" {
  account_id  = var.cloudflare_account_id
  bucket_name = cloudflare_r2_bucket.production["audit"].name
  rules = [for rule in jsondecode(file("${path.module}/../ops/backup/r2-audit-lock.json")).rules : {
    id      = rule.id
    enabled = rule.enabled
    prefix  = rule.prefix
    condition = {
      type            = rule.condition.type
      max_age_seconds = rule.condition.maxAgeSeconds
    }
  }]
}

# The Windows app's releases are public and signed (ADR 0034): the release workflow reads the feed from here.
resource "cloudflare_r2_custom_domain" "releases" {
  account_id  = var.cloudflare_account_id
  bucket_name = cloudflare_r2_bucket.production["releases"].name
  zone_id     = var.cloudflare_zone_id
  domain      = "releases.${local.domain}"
  enabled     = true
  min_tls     = "1.2"
}

resource "cloudflare_account_token" "bucket" {
  for_each = local.bucket_tokens

  account_id = var.cloudflare_account_id
  name       = "idleo production: ${each.key}"
  policies = [{
    effect            = "allow"
    permission_groups = [{ id = each.value.permission }]
    resources = jsonencode({
      "com.cloudflare.edge.r2.bucket.${var.cloudflare_account_id}_default_${cloudflare_r2_bucket.production[each.value.bucket].name}" = "*"
    })
  }]
}

# What the control plane makes each agent's one-hour key to its own session's folder with: Cloudflare gives that only to a
# token for all of R2, so it's the one token here that isn't kept to a bucket.
resource "cloudflare_account_token" "agents_keys" {
  account_id = var.cloudflare_account_id
  name       = "idleo production: agents' hourly keys"
  policies = [{
    effect            = "allow"
    permission_groups = [{ id = var.token_permissions.r2_write }]
    resources         = jsonencode({ "com.cloudflare.api.account.${var.cloudflare_account_id}" = "*" })
  }]
}
