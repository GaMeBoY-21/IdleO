#!/usr/bin/env python3
"""Production's accounts (docs/runbooks/going-online.md): whether each is there and lets us do what we need, asked of the
service itself. It changes nothing, sends no email, and never prints a key.

  accounts.py network <keys file>      whether this network reaches every service a launch asks; exit 1 if it doesn't
  accounts.py check <keys file>        a line for each thing that's wrong, in the runbook's order; exit 1 if any is
  accounts.py zone <keys file>         the domain's zone id at Cloudflare
  accounts.py permissions <keys file>  the ids of the token permissions infra/ gives out, as JSON
"""

import base64
import datetime
import hashlib
import hmac
import http.client
import json
import os
import re
import signal
import smtplib
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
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


def setting(name):
    """What deploy/domain.env says it is: the one place it's written."""
    value = read_keys(os.path.join(ROOT, "deploy", "domain.env")).get(name)
    if not value:
        raise SystemExit(f"deploy/domain.env names no {name}")
    return value


def domain():
    return setting("IDLEO_DOMAIN")


# How long one question may take, and one section's questions together: a network that drops or trickles what's sent is
# said to, never waited on.
ANSWER_IN = 15
SECTION_IN = 120


def together(jobs, limit, at_once=8):
    """Each job's answer, by its name, asked a few at a time: None for one that hasn't answered after the limit, in
    seconds. An error of a job's own is raised here. Nothing waits for a job that hangs, not even this program's end."""
    answers, errors, waiting = dict.fromkeys(jobs), [], list(jobs.items())

    def work():
        while waiting:
            try:
                name, job = waiting.pop(0)
            except IndexError:
                return
            try:
                answers[name] = job()
            except Exception as error:
                errors.append(error)

    workers = [threading.Thread(target=work, daemon=True) for _ in range(min(at_once, len(jobs)))]
    for worker in workers:
        worker.start()
    deadline = time.monotonic() + limit
    for worker in workers:
        worker.join(max(0, deadline - time.monotonic()))
    if errors:
        raise errors[0]
    return dict(answers)


# --- This network ---

# A connection that takes longer than this is too slow to launch on: a launch makes thousands.
SLOW = 4.0


def seconds_to(host, port):
    """How long a connection to the host takes, its certificate checked; None if it isn't made."""
    began = time.monotonic()
    try:
        with socket.create_connection((host, port), timeout=8) as plain:
            if port == 443:
                with ssl.create_default_context().wrap_socket(plain, server_hostname=host):
                    pass
            else:  # Mail: the server speaks first.
                plain.recv(1)
    except (OSError, ValueError):
        return None
    return time.monotonic() - began


def services(keys):
    """What a launch asks from this machine or its server, by the name a person knows, with the addresses."""
    grafana = urllib.parse.urlsplit(keys.get("GRAFANA_URL", "")).hostname or "grafana.com"
    region = f"{AWS_REGION}.amazonaws.com"
    servers = {
        "aws": {"AWS": [f"ec2.{region}", f"sts.{region}", f"ssm.{region}", f"servicequotas.{region}",
                        "budgets.amazonaws.com", "freetier.us-east-1.api.aws"]},
        "digitalocean": {"DigitalOcean": ["api.digitalocean.com"]},
    }
    return servers[PROVIDER] | {
        "Cloudflare": ["api.cloudflare.com", "cloudflare-dns.com"],
        "Tailscale": ["controlplane.tailscale.com", "login.tailscale.com"],
        "Google's sign-in": ["identitytoolkit.googleapis.com", "oauth2.googleapis.com"],
        "Resend": ["smtp.resend.com:2587"],
        "Grafana Cloud": [grafana],
        "GitHub": ["github.com", "api.github.com", "ghcr.io"],
        "Let's Encrypt": ["acme-v02.api.letsencrypt.org"],
    }


def held_back(keys):
    """The services this network blocks or slows, each with the addresses that didn't answer in time, twice."""
    wanted = {address: name for name, addresses in services(keys).items() for address in addresses}

    def ask(addresses):
        def job(address):
            host, _, port = address.partition(":")
            return lambda: seconds_to(host, int(port or 443))

        took = together({address: job(address) for address in addresses}, 10, at_once=len(addresses))
        return [address for address in addresses if took[address] is None or took[address] > SLOW]

    bad = ask(list(wanted))
    bad = ask(bad) if bad else []
    held = {}
    for address in bad:
        held.setdefault(wanted[address], []).append(address)
    return held


def another_network(name):
    return f"this network blocks or slows {name}: use another network, such as a phone's hotspot"


def network(path):
    held = held_back(read_keys(path))
    for name, addresses in held.items():
        print(f"  TO DO  {another_network(name)}  ({', '.join(addresses)})")
    if not held:
        print("  ready  this network reaches every service a launch asks")
    return 1 if held else 0


def call(url, body=None, headers=None, method=None):
    """The status and the JSON answered; a refusal is an answer too."""
    data = body if body is None or isinstance(body, bytes) else json.dumps(body).encode()
    request = urllib.request.Request(url, data=data, headers=headers or {}, method=method)
    request.add_header("User-Agent", "preflight")
    try:
        with urllib.request.urlopen(request, timeout=ANSWER_IN) as answer:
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


# --- AWS: its requests are signed here, so nothing needs installing ---

AWS_REGION = "ap-south-1"
AWS_USER = "idleo-opentofu"
AWS_POLICY = "infra/aws-policy.json"
# The quota an on-demand server of our type counts against: "Running On-Demand Standard (A, C, D, H, I, M, R, T, Z)
# instances", in vCPUs.
AWS_VCPU_QUOTA = "L-1216C47A"


def aws(keys, service, host, body, target=None, region=AWS_REGION, version="1.1"):
    """The status and the text AWS answers a POST with, signed with Signature Version 4."""
    now = datetime.datetime.now(datetime.timezone.utc)
    stamp, day = now.strftime("%Y%m%dT%H%M%SZ"), now.strftime("%Y%m%d")
    if target:
        data = json.dumps(body).encode()
        headers = {"content-type": f"application/x-amz-json-{version}", "x-amz-target": target}
    else:
        data = urllib.parse.urlencode(body).encode()
        headers = {"content-type": "application/x-www-form-urlencoded"}
    headers |= {"host": host, "x-amz-date": stamp}
    signed = ";".join(sorted(headers))
    listed = "".join(f"{name}:{headers[name]}\n" for name in sorted(headers))
    request = "\n".join(["POST", "/", "", listed, signed, hashlib.sha256(data).hexdigest()])
    scope = f"{day}/{region}/{service}/aws4_request"
    to_sign = "\n".join(["AWS4-HMAC-SHA256", stamp, scope, hashlib.sha256(request.encode()).hexdigest()])
    key = ("AWS4" + keys["AWS_SECRET_ACCESS_KEY"]).encode()
    for part in (day, region, service, "aws4_request"):
        key = hmac.new(key, part.encode(), hashlib.sha256).digest()
    signature = hmac.new(key, to_sign.encode(), hashlib.sha256).hexdigest()
    headers["authorization"] = (
        f"AWS4-HMAC-SHA256 Credential={keys['AWS_ACCESS_KEY_ID']}/{scope}, SignedHeaders={signed}, Signature={signature}"
    )
    try:
        with urllib.request.urlopen(urllib.request.Request(f"https://{host}/", data, headers), timeout=ANSWER_IN) as answer:
            return answer.status, answer.read().decode()
    except urllib.error.HTTPError as refused:
        return refused.code, refused.read().decode()


def tag(text, name):
    """The first <name> in what EC2 or STS answered."""
    found = re.search(rf"<{name}>([^<]*)</{name}>", text)
    return found[1] if found else ""


def ec2(keys, action, **parameters):
    body = {"Action": action, "Version": "2016-11-15"} | {k.replace("_", "."): v for k, v in parameters.items()}
    return aws(keys, "ec2", f"ec2.{AWS_REGION}.amazonaws.com", body)


def aws_default(name):
    """A variable's default in infra/variables.tf."""
    with open(os.path.join(ROOT, "infra", "variables.tf"), encoding="utf-8") as file:
        return re.search(rf'variable "{name}" {{.*?default\s*=\s*"?([^"\n]+)', file.read(), re.S)[1]


def may_make_the_server(keys, kind, image):
    """Each change infra/aws.tf makes, asked as a dry run: AWS answers whether it would have, and does nothing. What an
    action acts on is made up, and only a plain refusal counts: anything else it says is about the made-up thing."""
    made_up = {
        "VpcId": "vpc-00000000000000000",
        "SubnetId": "subnet-00000000000000000",
        "RouteTableId": "rtb-00000000000000000",
        "InternetGatewayId": "igw-00000000000000000",
        "GroupId": "sg-00000000000000000",
        "NetworkInterfaceId": "eni-00000000000000000",
        "AllocationId": "eipalloc-00000000000000000",
        "InstanceId": "i-00000000000000000",
        "VolumeId": "vol-00000000000000000",
    }

    def about(*names):
        return {name: made_up[name] for name in names}

    rule = {"IpPermissions_1_IpProtocol": "tcp", "IpPermissions_1_FromPort": "9443", "IpPermissions_1_ToPort": "9443",
            "IpPermissions_1_IpRanges_1_CidrIp": "192.0.2.1/32"}
    dry_runs = {
        "AllocateAddress": {"Domain": "vpc"},
        "AssociateAddress": about("AllocationId", "NetworkInterfaceId"),
        "AssociateRouteTable": about("RouteTableId", "SubnetId"),
        "AttachInternetGateway": about("InternetGatewayId", "VpcId"),
        "AuthorizeSecurityGroupEgress": about("GroupId") | rule,
        "AuthorizeSecurityGroupIngress": about("GroupId") | rule,
        "CreateInternetGateway": {},
        "CreateNetworkInterface": about("SubnetId"),
        "CreateRoute": about("RouteTableId", "InternetGatewayId") | {"DestinationCidrBlock": "0.0.0.0/0"},
        "CreateRouteTable": about("VpcId"),
        "CreateSecurityGroup": about("VpcId") | {"GroupName": "preflight", "GroupDescription": "preflight"},
        "CreateSubnet": about("VpcId") | {"CidrBlock": "172.20.0.0/24"},
        "CreateTags": {"ResourceId_1": made_up["VpcId"], "Tag_1_Key": "Name", "Tag_1_Value": "preflight"},
        "CreateVpc": {"CidrBlock": "172.20.0.0/24"},
        "DisableSerialConsoleAccess": {},
        "ImportKeyPair": {"KeyName": "preflight", "PublicKeyMaterial": "cHJlZmxpZ2h0"},
        "ModifyInstanceAttribute": about("InstanceId") | {"DisableApiTermination_Value": "true"},
        "ModifyInstanceMetadataOptions": about("InstanceId") | {"HttpTokens": "required"},
        "ModifyNetworkInterfaceAttribute": about("NetworkInterfaceId") | {"Description_Value": "preflight"},
        "ModifyVolume": about("VolumeId") | {"Size": "100"},
        "RevokeSecurityGroupEgress": about("GroupId") | rule,
        "RevokeSecurityGroupIngress": about("GroupId") | rule,
        "RunInstances": {"InstanceType": kind, "ImageId": image, "MinCount": "1", "MaxCount": "1"},
        "StartInstances": {"InstanceId_1": made_up["InstanceId"]},
        "StopInstances": {"InstanceId_1": made_up["InstanceId"]},
    }
    missing, problems = [], []
    answers = together(
        {action: lambda action=action, asked=asked: ec2(keys, action, DryRun="true", **asked) for action, asked in dry_runs.items()},
        SECTION_IN / 2)
    if None in answers.values():
        raise TimeoutError
    for action, (_, text) in answers.items():
        code = tag(text, "Code")
        if code == "UnauthorizedOperation":
            missing.append(f"ec2:{action}")
        elif action == "RunInstances" and code not in ("DryRunOperation", "MissingInput", "VPCIdNotSpecified"):
            problems.append(f"AWS wouldn't start a {kind}: {tag(text, 'Message') or code}")
    if missing:
        problems.insert(0, f"{AWS_USER} may not: {', '.join(missing)}. Give it {AWS_POLICY} as it is")
    return problems


def amazon(keys):
    status, text = aws(
        keys, "sts", f"sts.{AWS_REGION}.amazonaws.com", {"Action": "GetCallerIdentity", "Version": "2011-06-15"}
    )
    if status != 200:
        return [f"AWS doesn't know AWS_ACCESS_KEY_ID with AWS_SECRET_ACCESS_KEY ({tag(text, 'Code') or status})"]
    arn, account = tag(text, "Arn"), tag(text, "Account")
    if arn.endswith(":root"):
        return ["these are the root user's keys, which can do anything to the account: delete them (Security credentials "
                f"> Access keys) and make the IAM user {AWS_USER} its own"]
    if not arn.endswith(f":user/{AWS_USER}"):
        return [f"these are the keys of {arn.rpartition(':')[2]}, not of the IAM user {AWS_USER}"]

    problems = []
    status, text = aws(keys, "freetier", "freetier.us-east-1.api.aws", {}, "AWSFreeTierService.GetAccountPlanState",
                       region="us-east-1", version="1.0")
    plan = json.loads(text).get("accountPlanType") if status == 200 else None
    if plan == "FREE":
        problems.append("the account is on AWS's Free plan, which only starts small servers (2 vCPUs at most, and IdleO's "
                        "needs 4), and closes the account when the credit is used or after six months. Move it to the "
                        "Paid plan: at console.aws.amazon.com, signed in as root, the Cost and usage box on the home page "
                        "> Upgrade plan. The credit is still spent first")
    elif plan != "PAID":
        by_hand.append("AWS didn't say which plan the account is on: look yourself that it's the Paid plan, as the "
                       "runbook's section says, before launching")

    kind = aws_default("aws_instance_type")
    _, text = ec2(keys, "DescribeInstanceTypeOfferings", LocationType="availability-zone",
                  Filter_1_Name="instance-type", Filter_1_Value_1=kind)
    if tag(text, "Code"):
        problems.append(f"{AWS_USER} may not read Mumbai's servers ({tag(text, 'Code')}). Give it {AWS_POLICY} as it is")
        return problems
    if not tag(text, "location"):
        problems.append(f"Mumbai has no {kind}: choose another type in infra/variables.tf (ADR 0080 says what it must be)")
        return problems

    name = "/aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id"
    status, text = aws(keys, "ssm", f"ssm.{AWS_REGION}.amazonaws.com", {"Name": name}, "AmazonSSM.GetParameter")
    if status != 200:
        problems.append(f"{AWS_USER} may not read Ubuntu's newest image (ssm:GetParameter). Give it {AWS_POLICY} as it is")
    else:
        problems += may_make_the_server(keys, kind, json.loads(text)["Parameter"]["Value"])
    status, text = aws(keys, "budgets", "budgets.amazonaws.com", {"AccountId": account, "BudgetName": "idleo-credit-used"},
                    "AWSBudgetServiceGateway.DescribeBudget", region="us-east-1")
    if status == 403 or "AccessDenied" in text:
        problems.append(f"{AWS_USER} may not read our budgets (budgets:ViewBudget). Give it {AWS_POLICY} as it is")

    _, text = ec2(keys, "DescribeInstanceTypes", InstanceType_1=kind)
    needed = int(tag(text, "defaultVCpus") or 0)
    quota = None
    for action in ("GetServiceQuota", "GetAWSDefaultServiceQuota"):
        status, text = aws(keys, "servicequotas", f"servicequotas.{AWS_REGION}.amazonaws.com",
                           {"ServiceCode": "ec2", "QuotaCode": AWS_VCPU_QUOTA}, f"ServiceQuotasV20190624.{action}")
        if status == 200:
            quota = json.loads(text)["Quota"]["Value"]
            break
    if quota is None:
        problems.append(f"{AWS_USER} may not read the account's quotas (servicequotas:GetServiceQuota). Give it "
                        f"{AWS_POLICY} as it is")
    elif quota < needed:
        problems.append(
            f"the account may run {quota:g} vCPUs in Mumbai and the server needs {needed}: ask for {needed} in Service "
            'Quotas > AWS services > Amazon EC2 > "Running On-Demand Standard (A, C, D, H, I, M, R, T, Z) instances" '
            "> Request increase at account level (region Mumbai); AWS answers by email, often within a day"
        )
    return problems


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


# What a check can't settle itself, printed under its section: it doesn't hold a launch up.
by_hand = []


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


def password_policy_holds(config):
    """Whether Firebase itself refuses a password under 10 characters, for anyone who calls it directly (ADR 0084)."""
    policy = config.get("passwordPolicyConfig") or {}
    versions = policy.get("passwordPolicyVersions") or []
    shortest = ((versions[0].get("customStrengthOptions") or {}).get("minPasswordLength") or 0) if versions else 0
    return policy.get("passwordPolicyEnforcementState") == "ENFORCE" and shortest >= 10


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
    if status == 200 and not password_policy_holds(config):
        problems.append(
            "Firebase doesn't enforce passwords of 10 characters (Authentication > Settings > Password policy >"
            " Require enforcement, minimum length 10)"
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
        with smtplib.SMTP("smtp.resend.com", 2587, timeout=ANSWER_IN) as mail:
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


# The server's account is the chosen provider's alone (ADR 0080): nothing is asked of the other, or for its keys.
SERVERS = {
    "aws": (
        {"AWS_ACCESS_KEY_ID": r"AKIA[A-Z0-9]{16}", "AWS_SECRET_ACCESS_KEY": r"[A-Za-z0-9/+]{40}"},
        lambda keys, folder: amazon(keys),
    ),
    "digitalocean": (
        {"DIGITALOCEAN_TOKEN": r"dop_v1_[0-9a-f]{64}"},
        lambda keys, folder: digitalocean(keys),
    ),
}
PROVIDER = setting("IDLEO_SERVER_PROVIDER")
if PROVIDER not in SERVERS:
    raise SystemExit(f"IDLEO_SERVER_PROVIDER in deploy/domain.env must be {' or '.join(SERVERS)}, not {PROVIDER}")

# The runbook's section, the keys it needs with what each looks like, and the check once they're all there.
SECTIONS = (
    ("The server's account", *SERVERS[PROVIDER]),
    (
        "Cloudflare's keys",
        {"CLOUDFLARE_ACCOUNT_ID": r"[0-9a-f]{32}", "CLOUDFLARE_API_TOKEN": r"[A-Za-z0-9_-]{40,}"},
        lambda keys, folder: the_domain(keys) + cloudflare_token(keys),
    ),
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


# The services each section asks: with one held back, the section isn't asked at all.
ASKED = {
    "The server's account": ("AWS", "DigitalOcean"),
    "Cloudflare's keys": ("Cloudflare",),
    "Sign-in": ("Google's sign-in",),
    "Email": ("Resend", "Cloudflare"),
    "Alerts": ("Grafana Cloud",),
    "GitHub": ("GitHub",),
}


def why(unreachable):
    reason = getattr(unreachable, "reason", None) or unreachable  # What urllib wraps.
    if isinstance(reason, TimeoutError):
        return "it didn't answer in time"
    return f"it couldn't be asked ({reason or type(reason).__name__})"


def out_of_time(*_):
    raise TimeoutError


def check(path):
    keys = read_keys(path)
    folder = os.path.dirname(path)
    held = held_back(keys)
    signal.signal(signal.SIGALRM, out_of_time)
    wrong = 0
    for section, needed, ask in SECTIONS:
        problems = []
        by_hand.clear()
        for name, pattern in needed.items():
            value = keys.get(name, "")
            if name not in keys:
                problems.append(f"{name} is missing: add the line {name}= with it to private/go-online/keys.env")
            elif not value:
                problems.append(f"{name} is missing")
            elif not re.fullmatch(pattern, value):
                problems.append(f"{name} doesn't look right")
        blocked = [name for name in ASKED.get(section, ()) if name in held]
        if not problems and blocked:
            problems = [another_network(name) for name in blocked]
        elif not problems:
            signal.alarm(SECTION_IN)
            try:
                problems = ask(keys, folder)
            except (OSError, ValueError, http.client.HTTPException, smtplib.SMTPException) as unreachable:
                problems = [f"{why(unreachable)}: run this again, and if it's the same, use another network, such as a "
                            "phone's hotspot"]
            except subprocess.CalledProcessError:
                problems = ["openssl couldn't sign with the service account's key in firebase-admin.json: make a new one"]
            finally:
                signal.alarm(0)
        if problems:
            wrong += len(problems)
            anchor = re.sub(r"[^a-z0-9 -]", "", section.lower()).replace(" ", "-")
            print(f"  TO DO  {section}  ({RUNBOOK}#{anchor})")
            for problem in problems:
                print(f"           - {problem}")
        else:
            print(f"  ready  {section}")
        for note in by_hand:
            print(f"           ! {note}")
    return 1 if wrong else 0


def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    command, path = sys.argv[1:]
    if command in ("network", "check"):
        sys.exit(network(path) if command == "network" else check(path))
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
    try:
        main()
    except KeyboardInterrupt:  # preflight.sh says it stopped.
        sys.exit(130)
    except (OSError, http.client.HTTPException) as unreachable:
        sys.exit(f"  {why(unreachable)}")
