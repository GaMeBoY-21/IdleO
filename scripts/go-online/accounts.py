#!/usr/bin/env python3
"""Production's accounts (docs/runbooks/going-online.md): whether each is there and lets us do what we need, asked of the
service itself. It changes nothing, sends no email, and never prints a key.

  accounts.py check <keys file>        a line for each thing that's wrong, in the runbook's order; exit 1 if any is
  accounts.py zone <keys file>         the domain's zone id at Cloudflare
  accounts.py permissions <keys file>  the ids of the token permissions infra/ gives out, as JSON
"""

import base64
import json
import os
import re
import smtplib
import ssl
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = os.path.realpath(os.path.join(os.path.dirname(__file__), "..", ".."))
CLOUDFLARE = "https://api.cloudflare.com/client/v4"
RUNBOOK = "docs/runbooks/going-online.md"

# What infra/ gives its tokens, by Cloudflare's own names (infra/variables.tf).
PERMISSIONS = {
    "r2_bucket_write": "Workers R2 Storage Bucket Item Write",
    "r2_bucket_read": "Workers R2 Storage Bucket Item Read",
    "r2_write": "Workers R2 Storage Write",
    "pages_write": "Pages Write",
}


def read_keys(path):
    """The file's values. It is read, never run."""
    keys = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as lines:
            for line in lines:
                name, separator, value = line.strip().partition("=")
                if separator and re.fullmatch(r"[A-Z0-9_]+", name):
                    value = value.strip()
                    if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
                        value = value[1:-1]
                    keys[name] = value
    return keys


def domain():
    with open(os.path.join(ROOT, "deploy", "domain.env"), encoding="utf-8") as lines:
        for line in lines:
            if line.startswith("IDLEO_DOMAIN="):
                return line.strip().partition("=")[2]
    raise SystemExit("deploy/domain.env names no IDLEO_DOMAIN")


def call(url, body=None, headers=None, method=None):
    """The status and the JSON answered; a refusal is an answer too."""
    data = body if body is None or isinstance(body, bytes) else json.dumps(body).encode()
    request = urllib.request.Request(url, data=data, headers=headers or {}, method=method)
    request.add_header("User-Agent", "preflight")
    try:
        with urllib.request.urlopen(request, timeout=20) as answer:
            status, text = answer.status, answer.read()
    except urllib.error.HTTPError as refused:
        status, text = refused.code, refused.read()
    try:
        return status, json.loads(text or b"{}")
    except ValueError:
        return status, {}


def bearer(token):
    return {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}


def cloudflare(keys, path):
    return call(CLOUDFLARE + path, headers=bearer(keys["CLOUDFLARE_API_TOKEN"]))


def zone(keys):
    status, answer = cloudflare(keys, f"/zones?name={urllib.parse.quote(domain())}")
    found = answer.get("result") or []
    return found[0] if status == 200 and found else None


def permissions(keys):
    """Each permission's id, or None where Cloudflare lists none by that name."""
    status, answer = cloudflare(keys, f"/accounts/{keys['CLOUDFLARE_ACCOUNT_ID']}/tokens/permission_groups")
    if status != 200:
        return None
    by_name = {group["name"]: group["id"] for group in answer.get("result") or []}
    return {key: by_name.get(name) for key, name in PERMISSIONS.items()}


def dns(name, kind):
    """What the public DNS says, from Cloudflare's resolver."""
    _, answer = call(
        f"https://cloudflare-dns.com/dns-query?name={urllib.parse.quote(name)}&type={kind}",
        headers={"Accept": "application/dns-json"},
    )
    return [record["data"].strip('"').rstrip(".") for record in answer.get("Answer") or []]


# --- The checks: each a list of what's wrong, as words that say what to do ---


def the_domain(keys):
    name = domain()
    found = zone(keys)
    if not found:
        return [f"{name} isn't in the Cloudflare account this token is for: add it there (Domains > Onboard a domain), "
                "or, if you bought another name, put that one in deploy/domain.env"]
    if found.get("status") != "active":
        servers = " and ".join(found.get("name_servers") or [])
        return [f"Cloudflare is waiting for {name}'s nameservers: at the registrar, set them to {servers} "
                "(it can take some hours)"]
    if found["account"]["id"] != keys["CLOUDFLARE_ACCOUNT_ID"]:
        return [f"{name} is in another Cloudflare account than CLOUDFLARE_ACCOUNT_ID"]
    return []


def cloudflare_token(keys):
    problems = []
    account = keys["CLOUDFLARE_ACCOUNT_ID"]
    found = zone(keys)
    paths = [
        ("Account: Cloudflare Pages: Edit", f"/accounts/{account}/pages/projects"),
        ("Account: Workers R2 Storage: Edit (and R2 turned on in the account)", f"/accounts/{account}/r2/buckets"),
        ("Account: Account API Tokens: Edit", f"/accounts/{account}/tokens"),
    ]
    if found:
        at = f"/zones/{found['id']}"
        paths += [
            ("Zone: DNS: Edit", f"{at}/dns_records?per_page=1"),
            ("Zone: Zone Settings: Edit", f"{at}/settings/ssl"),
            ("Zone: Zone WAF: Edit", f"{at}/rulesets/phases/http_request_firewall_custom/entrypoint"),
            ("Zone: Single Redirect: Edit", f"{at}/rulesets/phases/http_request_dynamic_redirect/entrypoint"),
            ("Zone: Config Rules: Edit", f"{at}/rulesets/phases/http_config_settings/entrypoint"),
        ]
    for name, path in paths:
        status, _ = cloudflare(keys, path)
        if status not in (200, 404):  # No rules there yet is a 404, which only someone let in is told.
            problems.append(f"CLOUDFLARE_API_TOKEN lacks: {name}")
    if not problems:
        ids = permissions(keys) or {}
        missing = [name for key, name in PERMISSIONS.items() if not ids.get(key)]
        if missing:
            problems.append(f"Cloudflare lists no token permission called {', '.join(missing)}: "
                            "scripts/go-online/accounts.py names them")
    return problems


def digitalocean(keys):
    problems = []
    for name, path in (
        ("droplet", "droplets?per_page=1"),
        ("firewall", "firewalls?per_page=1"),
        ("ssh_key", "account/keys?per_page=1"),
        ("project", "projects?per_page=1"),
    ):
        status, _ = call(f"https://api.digitalocean.com/v2/{path}", headers=bearer(keys["DIGITALOCEAN_TOKEN"]))
        if status == 401:
            return ["DigitalOcean doesn't know DIGITALOCEAN_TOKEN"]
        if status != 200:
            problems.append(f"DIGITALOCEAN_TOKEN lacks the scopes of {name}")
    return problems


def google_token(account):
    """A token for the service account, signed with its own key by this machine's openssl."""

    def part(value):
        return base64.urlsafe_b64encode(json.dumps(value).encode()).rstrip(b"=")

    now = int(time.time())
    claims = {
        "iss": account["client_email"],
        "scope": "https://www.googleapis.com/auth/cloud-platform",
        "aud": "https://oauth2.googleapis.com/token",
        "iat": now,
        "exp": now + 600,
    }
    unsigned = part({"alg": "RS256", "typ": "JWT"}) + b"." + part(claims)
    with tempfile.NamedTemporaryFile("w") as key:  # Readable by its owner alone, and gone once it's signed.
        key.write(account["private_key"])
        key.flush()
        signature = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", key.name], input=unsigned, capture_output=True, check=True
        ).stdout
    assertion = unsigned + b"." + base64.urlsafe_b64encode(signature).rstrip(b"=")
    body = urllib.parse.urlencode(
        {"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": assertion.decode()}
    ).encode()
    _, answer = call(
        "https://oauth2.googleapis.com/token", body, {"Content-Type": "application/x-www-form-urlencoded"}
    )
    return answer.get("access_token")


def service_account(path):
    try:
        with open(path, encoding="utf-8") as file:
            account = json.load(file)
    except (OSError, ValueError):
        return None
    return account if all(account.get(k) for k in ("client_email", "private_key", "project_id")) else None


def sign_in(keys, folder):
    problems = []
    status, project = call(
        "https://identitytoolkit.googleapis.com/v1/projects?key=" + urllib.parse.quote(keys["FIREBASE_API_KEY"])
    )
    if status != 200:
        return ["Firebase doesn't know FIREBASE_API_KEY"]
    allowed = project.get("authorizedDomains", [])
    name = domain()
    for site in (name, f"app.{name}", f"host.{name}", f"admin.{name}"):
        if site not in allowed:
            problems.append(
                f"{site} isn't one of Firebase's authorised domains (Authentication > Settings > Authorized domains)"
            )
    account = service_account(os.path.join(folder, "firebase-admin.json"))
    if account is None:
        return problems + ["private/go-online/firebase-admin.json isn't the service account's key file"]
    if account["project_id"] != keys["FIREBASE_PROJECT_ID"]:
        problems.append("firebase-admin.json is for another Firebase project than FIREBASE_PROJECT_ID")
    token = google_token(account)
    if not token:
        return problems + ["Google refused the service account's key in firebase-admin.json: make a new one"]
    base = "https://identitytoolkit.googleapis.com"
    # Looking up nobody: refused unless the account may look people up, which deleting one needs too.
    status, _ = call(f"{base}/v1/projects/{account['project_id']}/accounts:lookup", {"localId": ["nobody"]}, bearer(token))
    if status != 200:
        problems.append("the service account needs the role Identity Toolkit Admin")
    status, config = call(f"{base}/admin/v2/projects/{account['project_id']}/config", headers=bearer(token))
    email_link = (config.get("signIn") or {}).get("email") or {}
    if status == 200 and not (email_link.get("enabled") and not email_link.get("passwordRequired")):
        problems.append(
            "Firebase's email-link sign-in is off (Authentication > Sign-in method > Email/Password > Email link)"
        )
    status, google = call(
        f"{base}/admin/v2/projects/{account['project_id']}/defaultSupportedIdpConfigs/google.com", headers=bearer(token)
    )
    if status == 404 or (status == 200 and not google.get("enabled")):
        problems.append("Firebase's Google sign-in is off (Authentication > Sign-in method > Google)")
    return problems


def email(keys):
    problems = []
    try:
        with smtplib.SMTP("smtp.resend.com", 2587, timeout=20) as mail:
            mail.starttls(context=ssl.create_default_context())
            mail.login("resend", keys["RESEND_API_KEY"])
    except smtplib.SMTPAuthenticationError:
        problems.append("Resend refused RESEND_API_KEY")
    name = f"mail.{domain()}"
    if not any("p=" in record for record in dns(f"resend._domainkey.{name}", "TXT")):
        problems.append(f"{name} isn't set up at Resend: its DKIM record isn't in the DNS yet")
    if not any("spf1" in record for record in dns(f"send.{name}", "TXT")):
        problems.append(f"{name} isn't set up at Resend: its SPF record isn't in the DNS yet")
    return problems


def alerts(keys):
    problems = []
    status, _ = call(
        f"{keys['GRAFANA_URL'].rstrip('/')}/api/v1/provisioning/contact-points",
        headers=bearer(keys["GRAFANA_RULES_TOKEN"]),
    )
    if status != 200:
        problems.append("Grafana refused GRAFANA_RULES_TOKEN: it's a service account's token, with the Admin role")
    status, _ = call(
        keys["GRAFANA_OTLP_ENDPOINT"].rstrip("/") + "/v1/metrics",
        b"",
        {"Authorization": keys["GRAFANA_OTLP_AUTHORIZATION"], "Content-Type": "application/x-protobuf"},
    )
    if status in (401, 403):
        problems.append("Grafana Cloud refused GRAFANA_OTLP_AUTHORIZATION")
    elif status == 404:
        problems.append("GRAFANA_OTLP_ENDPOINT isn't Grafana Cloud's OTLP address")
    # An empty write is refused as empty (400) by whoever let us in.
    user = base64.b64encode(f"{keys['GRAFANA_PROMETHEUS_USER']}:{keys['GRAFANA_PROMETHEUS_TOKEN']}".encode()).decode()
    status, _ = call(
        keys["GRAFANA_PROMETHEUS_URL"],
        b"",
        {"Authorization": f"Basic {user}", "Content-Type": "application/x-protobuf"},
    )
    if status in (401, 403):
        problems.append("Grafana Cloud refused GRAFANA_PROMETHEUS_USER with GRAFANA_PROMETHEUS_TOKEN")
    elif status == 404:
        problems.append("GRAFANA_PROMETHEUS_URL isn't the remote-write address, which ends in /api/prom/push")
    return problems


def github(keys):
    status, answer = call("https://api.github.com/repos/GaMeBoY-21/IdleO", headers=bearer(keys["GITHUB_STATUS_TOKEN"]))
    if status != 200:
        return ["GitHub refused GITHUB_STATUS_TOKEN"]
    if not (answer.get("permissions") or {}).get("push"):
        return ["GITHUB_STATUS_TOKEN isn't for this repository"]
    return []


# The runbook's section, the keys it needs with what each looks like, and the check once they're all there.
SECTIONS = (
    (
        "Cloudflare's keys",
        {"CLOUDFLARE_ACCOUNT_ID": r"[0-9a-f]{32}", "CLOUDFLARE_API_TOKEN": r"[A-Za-z0-9_-]{40,}"},
        lambda keys, folder: the_domain(keys) + cloudflare_token(keys),
    ),
    ("The server's account", {"DIGITALOCEAN_TOKEN": r"dop_v1_[0-9a-f]{64}"}, lambda keys, folder: digitalocean(keys)),
    ("The private network", {"TAILSCALE_AUTH_KEY": r"tskey-auth-.+"}, lambda keys, folder: []),
    (
        "Sign-in",
        {
            "FIREBASE_API_KEY": r"[^<>\s]+",
            "FIREBASE_AUTH_DOMAIN": r"[^<>/\s]+\.[^<>/\s]+",
            "FIREBASE_PROJECT_ID": r"[a-z0-9-]+",
        },
        sign_in,
    ),
    ("Email", {"RESEND_API_KEY": r"re_.+", "RESEND_WEBHOOK_SECRET": r"whsec_.+"}, lambda keys, folder: email(keys)),
    (
        "Alerts",
        {
            "GRAFANA_URL": r"https://[^/\s]+/?",
            "GRAFANA_RULES_TOKEN": r"glsa_.+",
            "ALERTS_TO": r"[^\s@]+@[^\s@]+",
            "GRAFANA_OTLP_ENDPOINT": r"https://.+/otlp/?",
            "GRAFANA_OTLP_AUTHORIZATION": r"Basic [A-Za-z0-9+/=]+",
            "GRAFANA_PROMETHEUS_URL": r"https://.+/api/prom/push",
            "GRAFANA_PROMETHEUS_USER": r"[0-9]+",
            "GRAFANA_PROMETHEUS_TOKEN": r"glc_.+",
        },
        lambda keys, folder: alerts(keys),
    ),
    ("GitHub", {"GITHUB_STATUS_TOKEN": r"github_pat_.+"}, lambda keys, folder: github(keys)),
    (
        "The grievance officer",
        {"GRIEVANCE_NAME": r".+", "GRIEVANCE_EMAIL": r"[^\s@]+@[^\s@]+", "GRIEVANCE_POSTAL_ADDRESS": r".{10,}"},
        lambda keys, folder: [],
    ),
)


def check(path):
    keys = read_keys(path)
    folder = os.path.dirname(path)
    wrong = 0
    for section, needed, ask in SECTIONS:
        problems = []
        for name, pattern in needed.items():
            value = keys.get(name, "")
            if not value:
                problems.append(f"{name} is missing")
            elif not re.fullmatch(pattern, value):
                problems.append(f"{name} doesn't look right")
        if not problems:
            try:
                problems = ask(keys, folder)
            except (OSError, smtplib.SMTPException, subprocess.CalledProcessError) as unreachable:
                problems = [f"it couldn't be asked: {type(unreachable).__name__}"]
        if problems:
            wrong += len(problems)
            anchor = re.sub(r"[^a-z0-9 -]", "", section.lower()).replace(" ", "-")
            print(f"  TO DO  {section}  ({RUNBOOK}#{anchor})")
            for problem in problems:
                print(f"           - {problem}")
        else:
            print(f"  ready  {section}")
    return 1 if wrong else 0


def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    command, path = sys.argv[1:]
    if command == "check":
        sys.exit(check(path))
    keys = read_keys(path)
    if command == "zone":
        found = zone(keys)
        if not found:
            sys.exit(1)
        print(found["id"])
    elif command == "permissions":
        found = permissions(keys)
        if not found or not all(found.values()):
            sys.exit(1)
        print(json.dumps(found))
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main()
