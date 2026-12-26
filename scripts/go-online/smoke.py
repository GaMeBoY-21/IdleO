#!/usr/bin/env python3
"""Production's smoke test (docs/runbooks/going-online.md, "Checking it works"): scripts/go-online/smoke.sh runs it.

  smoke.py sites      the four sites, the API and the agents' address, from outside
  smoke.py sign-in    signing in on the renter app, the host site and the admin site, in a real browser; and that a
                      password account whose email was never proved gets nowhere
  smoke.py job        a machine on GitHub's network links to production over gRPC, runs one short job, and the job's
                      output comes back
  smoke.py closed     with every country closed (launch.sh --closed): someone signed in can't start, and is told why
  smoke.py            sites, sign-in and job

With closed among the parts, sign-in leaves the person at the terms, which nobody can agree to while every country is
closed.

It prints a line for each check and exits 1 if any failed. It signs in as two people of its own, whose addresses are the
alerts' address with +idleo-smoke-renter and +idleo-smoke-host added, through Firebase's service account, so no email is
sent. The job's machine is marked as our own test machine, which nobody else's booking can reach, and is removed after.
"""

import json
import os
import re
import secrets
import socket
import ssl
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

import accounts

ROOT = accounts.ROOT
ONLINE = os.environ.get("IDLEO_ONLINE") or os.path.join(ROOT, "private", "go-online")
REPOSITORY = "GaMeBoY-21/IdleO"
IDENTITY = "https://identitytoolkit.googleapis.com/v1"
DOMAIN = accounts.domain()
SITES = {"website": f"https://{DOMAIN}", "app": f"https://app.{DOMAIN}", "host": f"https://host.{DOMAIN}", "admin": f"https://admin.{DOMAIN}"}
API = f"https://api.{DOMAIN}"
# So little that no real laptop is as cheap: the booking can only land on the test machine.
PRICE_PAISE_A_MINUTE = 2


class Failed(Exception):
    pass


failures = []
# Every country closed (launch.sh --closed): nobody gets past the terms.
CLOSED = "closed" in sys.argv[1:]


def check(what, test):
    """Runs one check and says how it went; what it returns is said too."""
    try:
        said = test()
    except Exception as problem:  # Whatever went wrong, it is this check that failed, and the next still runs.
        detail = getattr(problem, "stderr", None) or problem
        failures.append(what)
        print(f"smoke: FAIL {what}: {str(detail).strip()[-400:]}", flush=True)
        return False
    print(f"smoke: PASS {what}{f': {said}' if said else ''}", flush=True)
    return True


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *_):
        return None


def get(url, headers=None):
    """The status, headers and body, following no redirect."""
    request = urllib.request.Request(url, headers={"User-Agent": "idleo-smoke", **(headers or {})})
    try:
        with urllib.request.build_opener(NoRedirect).open(request, timeout=20) as answer:
            return answer.status, answer.headers, answer.read()
    except urllib.error.HTTPError as refused:
        return refused.code, refused.headers, refused.read()


def expect(condition, why):
    if not condition:
        raise Failed(why)


def wait_for(what, seconds, test, every=3):
    """What test() gives once it's something, asked again for up to so many seconds."""
    deadline = time.monotonic() + seconds
    while True:
        found = test()
        if found:
            return found
        expect(time.monotonic() < deadline, f"{what} didn't happen within {seconds} s")
        time.sleep(every)


# --- The sites, the API and the agents' address ---


def site_answers(url):
    status, headers, body = get(url + "/")
    expect(status == 200 and b"<html" in body.lower(), f"{url}/ answered {status}")
    expect("max-age=" in headers.get("Strict-Transport-Security", ""), "no HSTS header")
    expect(headers.get("Content-Security-Policy"), "no content security policy")


def redirects(url, to):
    status, headers, _ = get(url)
    expect(status in (301, 308) and headers.get("Location") == to, f"{url} answered {status} {headers.get('Location')}, not a redirect to {to}")


def admin_site_answers():
    status, headers, _ = get(SITES["admin"] + "/admin/")
    expect(status == 200 and "max-age=" in headers.get("Strict-Transport-Security", ""), f"it answered {status}")


def api_answers():
    status, headers, _ = get(API + "/actuator/health/readiness")
    expect(status == 200, f"its readiness answered {status}")
    expect("max-age=" in headers.get("Strict-Transport-Security", ""), "no HSTS header")
    status, headers, _ = get(API + "/v1/public/availability", {"Origin": SITES["website"]})
    expect(status == 200, f"its prices answered {status}")
    expect(headers.get("Access-Control-Allow-Origin") == SITES["website"], "the website may not ask it")
    status, _, _ = get(API + "/v1/me")
    expect(status == 401, f"it answered {status} to someone not signed in")


def agents_address():
    """It shows the certificate our own authority made, which is the one every agent trusts."""
    context = ssl.create_default_context(cafile=os.path.join(ROOT, "deploy", "clusters", "production", "agents-root.pem"))
    context.set_alpn_protocols(["h2"])
    with socket.create_connection((f"agents.{DOMAIN}", 9443), timeout=20) as raw:
        with context.wrap_socket(raw, server_hostname=f"agents.{DOMAIN}") as connection:
            return connection.version()


def port_closed(port):
    address = socket.gethostbyname(f"agents.{DOMAIN}")
    try:
        socket.create_connection((address, port), timeout=5).close()
    except OSError:
        return
    raise Failed("it's open to the internet")


def sites():
    for name in ("website", "app", "host"):
        check(f"{SITES[name]} over HTTPS", lambda url=SITES[name]: site_answers(url))
    check(f"{SITES['admin']} over HTTPS", admin_site_answers)
    check("plain HTTP is sent to HTTPS", lambda: redirects(f"http://app.{DOMAIN}/", f"https://app.{DOMAIN}/"))
    check(f"www.{DOMAIN} is sent to {DOMAIN}", lambda: redirects(f"https://www.{DOMAIN}/", f"https://{DOMAIN}/"))
    check("an old hosting address is sent to the host site, question and all",
          lambda: redirects(f"{SITES['app']}/hosting/machine/?id=1", f"{SITES['host']}/laptop/?id=1"))
    check("the API", api_answers)
    check("the agents' address, gRPC over TLS", agents_address)
    for port, name in ((22, "SSH"), (6443, "the Kubernetes API"), (443, "the web port past Cloudflare")):
        check(f"{name} is closed on the server's own address", lambda port=port: port_closed(port))


# --- People ---


class Firebase:
    """Signs the smoke test's own people in, as Firebase's service account, the way an emailed link would."""

    def __init__(self):
        self.keys = accounts.read_keys(os.path.join(ONLINE, "keys.env"))
        self.account = accounts.service_account(os.path.join(ONLINE, "firebase-admin.json"))
        expect(self.account, "private/go-online/firebase-admin.json isn't there")
        self.token = accounts.google_token(self.account)
        expect(self.token, "Google refused the service account's key")

    def email(self, who):
        name, _, host = self.keys["ALERTS_TO"].partition("@")
        return f"{name.partition('+')[0]}+idleo-smoke-{who}@{host}"

    def link(self, who, site):
        """A sign-in link for a site, as the address it lands on there."""
        status, answer = accounts.call(
            f"{IDENTITY}/projects/{self.account['project_id']}/accounts:sendOobCode",
            {"requestType": "EMAIL_SIGNIN", "email": self.email(who), "returnOobLink": True, "canHandleCodeInApp": True,
             "continueUrl": f"{SITES[site]}/sign-in/finish/"},
            accounts.bearer(self.token))
        expect(status == 200, f"Firebase wouldn't make a sign-in link ({status}: {answer.get('error', {}).get('message')})")
        return f"{SITES[site]}/sign-in/finish/?{urllib.parse.urlsplit(answer['oobLink']).query}"

    def sign_in(self, who):
        code = urllib.parse.parse_qs(urllib.parse.urlsplit(self.link(who, "app")).query)["oobCode"][0]
        status, answer = accounts.call(
            f"{IDENTITY}/accounts:signInWithEmailLink?key={urllib.parse.quote(self.keys['FIREBASE_API_KEY'])}",
            {"email": self.email(who), "oobCode": code}, {"Content-Type": "application/json"})
        expect(status == 200, f"Firebase wouldn't sign {who} in ({status}: {answer.get('error', {}).get('message')})")
        return answer["idToken"]


    def unproved(self):
        """Someone who makes a password account for an address they never proved: Firebase lets them, our API doesn't."""
        key = urllib.parse.quote(self.keys["FIREBASE_API_KEY"])
        status, made = accounts.call(
            f"{IDENTITY}/accounts:signUp?key={key}",
            {"email": f"smoke-{secrets.token_hex(8)}@example.com", "password": secrets.token_urlsafe(18), "returnSecureToken": True},
            {"Content-Type": "application/json"})
        expect(status == 200, f"Firebase wouldn't make the account ({status}: {made.get('error', {}).get('message')})")
        try:
            status, answer = accounts.call(API + "/v1/me", headers=accounts.bearer(made["idToken"]))
            expect(status == 403 and answer.get("type", "").endswith("/email-not-verified"),
                   f"the API answered {status} {answer.get('type', '')}, not email-not-verified")
        finally:
            accounts.call(f"{IDENTITY}/projects/{self.account['project_id']}/accounts:delete", {"localId": made["localId"]},
                          accounts.bearer(self.token))
        return "refused, and deleted again"


class Person:
    """Someone signed in, as the API sees them."""

    def __init__(self, token, api=API):
        self.token = token
        self.api = api

    def ask(self, method, path, body=None, key=None):
        """The API's answer; a booking told to try again is sent again, as the app does."""
        headers = {**accounts.bearer(self.token), **({"Idempotency-Key": f'"{key}"'} if key else {})}
        for _ in range(4):
            status, answer = accounts.call(self.api + path, body, headers, method)
            if status != 429:
                break
            time.sleep(2)
        expect(status < 300, f"{method} {path} answered {status} {answer.get('type', '')} {answer.get('detail', '')}")
        return answer

    def let_in(self, invite):
        """Agrees to the notices, chooses a username and uses an invite, once; invite() makes one only when it's needed."""
        me = self.ask("GET", "/v1/me")
        if not me["notices"]["accepted"] or not me["notices"]["ageConfirmed"]:
            me = self.ask("POST", "/v1/me/notices", {
                "termsVersion": me["notices"]["termsVersion"], "privacyVersion": me["notices"]["privacyVersion"],
                "ageConfirmed": True, "country": "IN"})
        if me.get("username") is None:
            # Every account has a username (ADR 0077); the smoke test's own, made from its id, the same every run.
            name = "smoke" + "".join(chr(97 + int(c, 16) % 26) for c in me["id"].replace("-", "")[-12:])
            self.ask("PUT", "/v1/me/username", {"username": name}, key=f"username-{name}")
        if not {"renting", "hosting"} <= set(me["unlocked"]):
            me = self.ask("POST", "/v1/me/activate", {"code": invite()})
        self.id = me["id"]
        return self


def operator(*arguments):
    """An operator command on production's cluster."""
    done = subprocess.run(
        [os.path.join(ROOT, "scripts", "k8s", "ops.sh"), *arguments], capture_output=True, text=True,
        env={**os.environ, "IDLEO_CLUSTER": "production", "OPERATOR": "smoke-test"})
    expect(done.returncode == 0, f"{arguments[0]} failed: {(done.stdout + done.stderr)[-400:]}")
    return done.stdout


def invite():
    made = operator("create-invites", "--count", "1", "--note", "smoke test", "--expires", "1d")
    return re.search(r"IDLE-[A-Z0-9]{4}-[A-Z0-9]{4}", made).group(0)


# --- Signing in, in a browser ---


def sign_in():
    def everywhere():
        firebase = Firebase()
        if not CLOSED:
            Person(firebase.sign_in("renter")).let_in(invite)
        # One site at a time, each link made just before it's opened: Firebase may stop taking an address's earlier links
        # once it has made a newer one.
        for site in ("app", "host", "admin"):
            visit = {"site": site, "url": firebase.link("renter", site), "email": firebase.email("renter")}
            done = subprocess.run(["node", "scripts/live-sign-in.ts"], cwd=os.path.join(ROOT, "web"), input=json.dumps([visit]),
                                  capture_output=True, text=True)
            _, _, problem = done.stdout.strip().partition(" ")
            if done.returncode != 0 or problem:
                problem = problem or done.stderr.strip()[-400:] or "the browser stopped without saying why"
                failures.append(site)
            print(f"smoke: {'FAIL' if problem else 'PASS'} signing in on {SITES[site]}{f': {problem}' if problem else ''}", flush=True)

    check("signing in on each site", everywhere)
    check("a password account with an unproved email", lambda: Firebase().unproved())


# --- Every country closed ---


def closed():
    def refused():
        renter = Person(Firebase().sign_in("renter"))
        notices = renter.ask("GET", "/v1/me")["notices"]
        status, answer = accounts.call(API + "/v1/me/notices", {
            "termsVersion": notices["termsVersion"], "privacyVersion": notices["privacyVersion"], "ageConfirmed": True,
            "country": "IN"}, accounts.bearer(renter.token), "POST")
        expect(status == 403 and answer.get("type", "").endswith("/country-not-open"),
               f"agreeing to the terms in India answered {status} {answer.get('type', '')}, not country-not-open")
        return "India is closed: someone signed in is told so, and can't start"

    check("every country closed", refused)


# --- A job ---


def gh(*arguments):
    return subprocess.run(["gh", *arguments, "--repo", REPOSITORY], check=True, capture_output=True, text=True).stdout


class Machine:
    """The test machine: the smoke workflow's, on GitHub."""

    def __init__(self):
        self.name = f"smoke-{secrets.token_hex(4)}"
        gh("workflow", "run", "smoke.yml", "--ref", "main", "-f", f"id={self.name}")

        def run():
            runs = json.loads(gh("run", "list", "--workflow", "smoke.yml", "--limit", "10", "--json", "databaseId,displayTitle"))
            return next((r["databaseId"] for r in runs if r["displayTitle"] == f"smoke {self.name}"), None)

        self.run = str(wait_for("GitHub starting the test machine", 120, run))

    def link(self):
        """The link it asks to be approved at: an artifact, once the agent is built."""

        def fetched():
            state = json.loads(gh("run", "view", self.run, "--json", "status,conclusion"))
            expect(state["status"] != "completed", f"the test machine's run ended ({state['conclusion']}): gh run view {self.run} --log-failed")
            with tempfile.TemporaryDirectory() as folder:
                got = subprocess.run(["gh", "run", "download", self.run, "--name", "link", "--dir", folder, "--repo", REPOSITORY], capture_output=True)
                if got.returncode == 0:
                    with open(os.path.join(folder, "link.txt"), encoding="utf-8") as file:
                        return file.read().strip()
            return None

        return wait_for("the agent asking to be linked", 900, fetched, every=10)

    def stop(self):
        subprocess.run(["gh", "run", "cancel", self.run, "--repo", REPOSITORY], capture_output=True)


def run_job(host_owner, renter, machine, said=print):
    """Links the machine, books the diagnostics job on it and downloads what it wrote."""
    approved = host_owner.ask("POST", f"/v1/host-links/{link_id(machine.link())}/approve",
                              {"name": "Smoke test", "batchPricePaisePerMin": PRICE_PAISE_A_MINUTE, "gpuTempCapC": 85, "keepFreeGb": 10})
    host = approved["hostId"]
    try:
        said(f"smoke: linked the test machine, host {host}", flush=True)
        operator("test-machine", "--host", host, "--renter", renter.id, "--reason", "Production's smoke test")
        wait_for("the test machine connecting over gRPC", 300, lambda: host_owner.ask("GET", f"/v1/hosts/{host}")["online"])
        said("smoke: PASS the agent dials in over gRPC and is online", flush=True)
        operator("activate-host", "--host", host, "--reason", "Production's smoke test")
        operator("grant-credits", "--user", renter.id, "--paise", "500", "--reason", "Production's smoke test", "--key", f"smoke-{time.strftime('%Y%m')}-{renter.id}")
        booked = renter.ask("POST", "/v1/sessions",
                            {"templateId": "cuda-smoke-test", "maxPricePaisePerMin": PRICE_PAISE_A_MINUTE, "maxSpendPaise": 50},
                            key=f"smoke-{secrets.token_hex(8)}")["id"]

        def ended():
            session = renter.ask("GET", f"/v1/sessions/{booked}")
            return session if session["endedAt"] else None

        session = wait_for(f"session {booked} ending", 420, ended)
        expect(session["state"] == "COMPLETED", f"session {booked} ended {session['state']} ({session['errorCode']})")
        expect(session["hostId"] == host, f"session {booked} ran on another machine")
        files = renter.ask("GET", f"/v1/sessions/{booked}/outputs")["files"]
        link = next((f["url"] for f in files if f["path"] == "result.json"), None)
        expect(link, f"session {booked} has no result.json among its outputs")
        status, _, body = get(link)
        expect(status == 200 and isinstance(json.loads(body), dict), f"its output answered {status}")
        return f"session {booked}, {len(body)} bytes of output"
    finally:
        machine.stop()
        host_owner.ask("DELETE", f"/v1/hosts/{host}")


def link_id(address):
    return re.search(r"/link/([^/]+)/?$", address).group(1)


def job():
    def whole():
        firebase = Firebase()
        renter = Person(firebase.sign_in("renter")).let_in(invite)
        host_owner = Person(firebase.sign_in("host")).let_in(invite)
        machine = Machine()
        try:
            return run_job(host_owner, renter, machine)
        finally:
            machine.stop()

    check("a short job, and its output downloaded", whole)


def main():
    parts = {"sites": sites, "sign-in": sign_in, "job": job, "closed": closed}
    wanted = sys.argv[1:] or ["sites", "sign-in", "job"]
    for part in wanted:
        if part not in parts:
            raise SystemExit(__doc__)
        parts[part]()
    print(f"smoke: {'all passed' if not failures else f'{len(failures)} failed'}")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
