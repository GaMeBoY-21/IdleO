# The domain's zone at Cloudflare, on its free plan (ADR 0069): the DNS records, HTTPS, and what's stopped at its edge.

locals {
  api_host = "api.${local.domain}"
}

# --- DNS ---------------------------------------------------------------------------------------------------------------

# The API, through Cloudflare.
resource "cloudflare_dns_record" "api" {
  zone_id = var.cloudflare_zone_id
  name    = local.api_host
  type    = "A"
  content = digitalocean_droplet.production.ipv4_address
  proxied = true
  ttl     = 1
}

# The agents' gRPC, straight to the server: mutual TLS ends at the control plane, so nothing may stand between.
resource "cloudflare_dns_record" "agents" {
  zone_id = var.cloudflare_zone_id
  name    = "agents.${local.domain}"
  type    = "A"
  content = digitalocean_droplet.production.ipv4_address
  proxied = false
  ttl     = 300
}

# What a mail server does with mail that says it's ours and isn't: nothing yet, while the first weeks' mail is watched
# (docs/runbooks/email.md). Resend's own records are added from Resend's page.
resource "cloudflare_dns_record" "dmarc" {
  zone_id = var.cloudflare_zone_id
  name    = "_dmarc.${local.domain}"
  type    = "TXT"
  content = "\"v=DMARC1; p=none;\""
  ttl     = 3600
}

# --- HTTPS ------------------------------------------------------------------------------------------------------------

resource "cloudflare_zone_setting" "ssl" {
  zone_id    = var.cloudflare_zone_id
  setting_id = "ssl"
  # Cloudflare to the server is HTTPS too, with the certificate checked.
  value = "strict"
}

resource "cloudflare_zone_setting" "min_tls" {
  zone_id    = var.cloudflare_zone_id
  setting_id = "min_tls_version"
  value      = "1.2"
}

# Off: it would redirect Let's Encrypt's check of the API's certificate, which is plain HTTP. The rule below redirects
# everything else.
resource "cloudflare_zone_setting" "always_https" {
  zone_id    = var.cloudflare_zone_id
  setting_id = "always_use_https"
  value      = "off"
}

# As the sites' own header says (web/src/security/headers.ts), so the API says it too.
resource "cloudflare_zone_setting" "hsts" {
  zone_id    = var.cloudflare_zone_id
  setting_id = "security_header"
  value = {
    strict_transport_security = {
      enabled            = true
      max_age            = 63072000
      include_subdomains = true
      preload            = true
      nosniff            = true
    }
  }
}

resource "cloudflare_ruleset" "redirects" {
  zone_id = var.cloudflare_zone_id
  name    = "idleo redirects"
  kind    = "zone"
  phase   = "http_request_dynamic_redirect"

  rules = [
    {
      ref         = "www"
      description = "www is the website"
      expression  = "http.host eq \"www.${local.domain}\""
      action      = "redirect"
      action_parameters = {
        from_value = {
          status_code           = 301
          preserve_query_string = true
          target_url            = { expression = "concat(\"https://${local.domain}\", http.request.uri.path)" }
        }
      }
    },
    {
      ref         = "https"
      description = "HTTPS everywhere, but for Let's Encrypt's check of a certificate"
      expression  = "not ssl and not starts_with(http.request.uri.path, \"/.well-known/acme-challenge/\")"
      action      = "redirect"
      action_parameters = {
        from_value = {
          status_code           = 301
          preserve_query_string = true
          target_url            = { expression = "concat(\"https://\", http.host, http.request.uri.path)" }
        }
      }
    },
  ]
}

# --- What the edge leaves alone ---------------------------------------------------------------------------------------

# Nothing rewrites our pages (their content security policy would refuse what's added), and no caller without a browser,
# our Python client and CLI among them, is turned away for it.
resource "cloudflare_ruleset" "configuration" {
  zone_id = var.cloudflare_zone_id
  name    = "idleo configuration"
  kind    = "zone"
  phase   = "http_config_settings"

  rules = [
    {
      ref         = "untouched"
      description = "Pages are served as built, and the API answers programs"
      expression  = "true"
      action      = "set_config"
      action_parameters = {
        bic                      = false
        disable_rum              = true
        disable_zaraz            = true
        email_obfuscation        = false
        rocket_loader            = false
        opportunistic_encryption = false
      }
    },
  ]
}

# --- WAF --------------------------------------------------------------------------------------------------------------

# Ours beside Cloudflare's free managed ruleset, which is on for every zone. The free plan has 5 rules.
resource "cloudflare_ruleset" "waf" {
  zone_id = var.cloudflare_zone_id
  name    = "idleo waf"
  kind    = "zone"
  phase   = "http_request_firewall_custom"

  rules = [
    {
      ref         = "internal"
      description = "The API's own management and documentation, but the two health checks the uptime check asks for"
      expression = join(" or ", concat(
        ["(starts_with(lower(http.request.uri.path), \"/actuator\") and not http.request.uri.path in {\"/actuator/health/liveness\" \"/actuator/health/readiness\"})"],
        [for path in ["/v3/api-docs", "/swagger-ui", "/internal/"] : "starts_with(lower(http.request.uri.path), \"${path}\")"],
      ))
      action = "block"
    },
    {
      ref         = "scanners"
      description = "Files we have none of, which only scanners ask for"
      expression = join(" or ", [
        "ends_with(lower(http.request.uri.path), \".php\")",
        "http.request.uri.path contains \"/.env\"",
        "http.request.uri.path contains \"/.git/\"",
        "http.request.uri.path contains \"/wp-\"",
        "http.request.uri.path contains \"/cgi-bin/\"",
      ])
      action = "block"
    },
    {
      ref         = "methods"
      description = "Methods the API has none of"
      expression  = "http.host eq \"${local.api_host}\" and not http.request.method in {\"GET\" \"HEAD\" \"POST\" \"PUT\" \"PATCH\" \"DELETE\" \"OPTIONS\"}"
      action      = "block"
    },
  ]
}

# The free plan's one rate rule: 300 requests in 10 seconds from one address, on the API's paths. It stops a flood, not a
# person: many phones share one address in India, and the control plane has each account's own limits.
resource "cloudflare_ruleset" "rate" {
  zone_id = var.cloudflare_zone_id
  name    = "idleo rate limits"
  kind    = "zone"
  phase   = "http_ratelimit"

  rules = [
    {
      ref         = "api"
      description = "A flood of API calls from one address"
      expression  = "starts_with(http.request.uri.path, \"/v1/\") or starts_with(http.request.uri.path, \"/admin/v1/\")"
      action      = "block"
      ratelimit = {
        characteristics     = ["ip.src", "cf.colo.id"]
        period              = 10
        requests_per_period = 300
        mitigation_timeout  = 10
      }
    },
  ]
}
