# The four sites on Cloudflare Pages (docs/runbooks/deployment.md). The pages workflow (.github/workflows/pages.yml)
# builds and uploads each; this makes their projects and addresses, and the token that workflow uploads with.

locals {
  sites = {
    website = local.domain
    app     = "app.${local.domain}"
    host    = "host.${local.domain}"
    admin   = "admin.${local.domain}"
  }
}

resource "cloudflare_pages_project" "site" {
  for_each = local.sites

  account_id        = var.cloudflare_account_id
  name              = "idleo-${each.key}"
  production_branch = "main"
}

resource "cloudflare_dns_record" "site" {
  for_each = local.sites

  zone_id = var.cloudflare_zone_id
  name    = each.value
  type    = "CNAME"
  content = cloudflare_pages_project.site[each.key].subdomain
  proxied = true
  ttl     = 1
}

resource "cloudflare_pages_domain" "site" {
  for_each = local.sites

  account_id   = var.cloudflare_account_id
  project_name = cloudflare_pages_project.site[each.key].name
  name         = each.value
  depends_on   = [cloudflare_dns_record.site]
}

# www only redirects (cloudflare.tf): it needs an address at Cloudflare's edge, which nothing is behind.
resource "cloudflare_dns_record" "www" {
  zone_id = var.cloudflare_zone_id
  name    = "www.${local.domain}"
  type    = "CNAME"
  content = local.domain
  proxied = true
  ttl     = 1
}

resource "cloudflare_account_token" "pages" {
  account_id = var.cloudflare_account_id
  name       = "idleo: upload the sites"
  policies = [{
    effect            = "allow"
    permission_groups = [{ id = var.token_permissions.pages_write }]
    resources         = jsonencode({ "com.cloudflare.api.account.${var.cloudflare_account_id}" = "*" })
  }]
}
