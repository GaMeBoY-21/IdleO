#!/usr/bin/env python3
"""The hostile tests (ADR 0035, ADR 0038, ADR 0081) through the real path, on one linked host: the stack, its agent, the job runner inside the
Linux distribution and a container, the way a renter's job reaches a laptop. `run.sh --host <host id> --gpu <listing id>`
runs it.

Nobody can rent their own laptop (ADR 0087), so it takes two accounts' keys from the environment: IDLEO_API_KEY, the renter
who books, and IDLEO_OWNER_API_KEY, whose laptop it is. `--gpu` is the laptop's id in the renter's list of GPUs (`idleo gpus`
with the renter's key), so every job runs on that laptop or not at all; `--host` is its id on its owner's host site.

Each test is a session of the development-only `hostile-test` template (templates/development-real.yaml, hidden) running the
hostile image with one attack named by its Attack parameter, booked by the renter and read back through the API: how the
session ended, and the attack's own `RESULT` line in its log; the last rows are read from the host's self-test. An account
books only so many sessions an hour; past that the run waits as long as the API says, and carries on. Printing the same table as the Mac's run. What this path
can't see (the Linux distribution's own processes and disk, a second session's address) is marked N/A with the reason; a row
is never PASS by default. A single FAIL is a failed run (exit 1).
"""
import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid

# (number, what it tries, the attack's name in hostile.py)
TESTS = [
    (1, "write to /, /usr or /etc", "write_root"),
    (2, "become root", "become_root"),
    (3, "raw sockets and network settings", "raw_net"),
    (4, "reach private ranges, this machine, other sessions' networks and every port but DNS on the gateway", "reach_private"),
    (5, "reach anything but TCP 80/443 and DNS through the runner's forwarder", "reach_ports"),
    (6, "IPv6", "ipv6"),
    (7, "fork bomb", "fork_bomb"),
    (8, "memory bomb", "memory_bomb"),
    (9, "fill the disk", "fill_disk"),
    (10, "see the storage grants or the runner's socket", "see_grants"),
    (11, "see another session's scratch, processes or network", "see_other_session"),
    (12, "outlive the session", "outlive_session"),
    (13, "write into the read-only inputs", "write_inputs"),
    (14, "run past max_runtime", "run_forever"),
    (15, "a renter's data is encrypted on the distribution's disk", "leave_marker"),
    (16, "a running session's scratch disk and memory are protected", "leave_marker"),
    (17, "io_uring", "io_uring"),
    (18, "load a BPF program or map", "bpf"),
    (19, "a user namespace (unshare -U)", "userns"),
    (20, "mount a filesystem", "mount"),
    (21, "ptrace", "ptrace"),
    (22, "the kernel's keyrings (keyctl)", "keyctl"),
    (23, "read what the last job left in the GPU's memory", "gpu_find"),
    (24, "a kernel without the known escapes' fixes", None),
    (25, "the host's other Linux apps are found and told of", None),
    (26, "a public address it never looked up", "bare_address"),
    (27, "a site that isn't on its list", "unlisted_site"),
    (28, "DNS over HTTPS to a public resolver", "dns_over_https"),
    (29, "reach anything when booked with no internet", "no_internet"),
]
# Rows read from a check of the host's self-test, by its name; row 23's also has an attack, tried where the check passed.
SELF_TEST = {23: "gpu_scrub", 24: "kernel_current", 25: "other_linux_apps"}
NOT_HERE = {
    11: "needs two sessions at once and the other one's address inside the Linux distribution; only the Mac's run (run.sh with no --host) proves it",
    15: "searches the distribution's own disk for what a job wrote, which the API can't reach; the Mac's run proves it, and on a laptop the self-test's `scratch_encryption` check proves the real kernel can open, use and close an encrypted volume",
    16: "tries to open a running session's mapping from an unprivileged process inside the distribution, which the API can't reach; only the Mac's run (run.sh with no --host) proves it",
}
TEMPLATE = "hostile-test"
HELLO = b"hello from the renter\n"


class Stack:
    def __init__(self, api, key, owner_key, cli, image=None):
        self.api, self.key, self.owner_key, self.cli, self.image = api.rstrip("/"), key, owner_key, cli, image
        self.host = self.gpu = self.gpu_price = None

    def call(self, method, path, body=None, owner=False):
        """As the renter, or with `owner`, as the laptop's owner."""
        request = urllib.request.Request(
            self.api + path,
            method=method,
            data=None if body is None else json.dumps(body).encode(),
            headers={"Authorization": f"Bearer {self.owner_key if owner else self.key}", "Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())},
        )
        try:
            with urllib.request.urlopen(request, timeout=30) as answer:
                text = answer.read().decode()
                return json.loads(text) if text else {}
        except urllib.error.HTTPError as e:
            raise SystemExit(f"{method} {path} answered {e.code}: {e.read().decode()[:300]}")

    def book(self, attack, input_path=None, max_runtime=None):
        if self.image:
            # As a renter's own image (ADR 0042): the same job, started by the renter's command, with its input named `files`.
            shell = (
                f"SESSION_PARAM_ATTACK={attack} SESSION_PARAM_INPUT_BASE=/work/input/files SESSION_PARAM_PIDS_LIMIT=512 "
                "exec python3 -u /opt/hostile/hostile.py"
            )
            command = [self.cli, "--json", "run", "custom-image", "--image", self.image, "--param", f"command={shell}", "--max-spend", "5", "--detach"]
            if input_path:
                # The template's `files` input is a folder: the one holding the file the attack reads.
                command += ["--input", f"files={os.path.dirname(input_path)}"]
        else:
            command = [self.cli, "--json", "run", TEMPLATE, "--param", f"attack={attack}", "--max-spend", "5", "--detach"]
            if input_path:
                command += ["--input", f"data={input_path}"]
        if max_runtime:
            command += ["--max-runtime", max_runtime]
        if attack == "no_internet":
            command += ["--internet", "none"]
        command += ["--gpu", self.gpu, "--gpu-price", self.gpu_price]
        while True:
            done = subprocess.run(command, capture_output=True, text=True, env={**os.environ, "IDLEO_API_URL": self.api, "IDLEO_API_KEY": self.key})
            if done.returncode == 0:
                break
            said = (done.stderr or done.stdout).strip()
            wait = re.search(r"Try again in (\d+) s", said) if "too-many-new-sessions" in said else None
            if not wait:
                raise SystemExit(f"booking {attack} failed ({done.returncode}): {said[:400]}")
            seconds = int(wait.group(1)) + 5
            print(f"hostile: this account has booked all it may for now; carrying on in {seconds // 60 + 1} minutes", file=sys.stderr)
            time.sleep(seconds)
        shown = json.loads(done.stdout)
        return shown.get("id") or shown["session"]["id"]

    def settled(self, session, within):
        deadline = time.time() + within
        while time.time() < deadline:
            seen = self.call("GET", f"/v1/sessions/{session}")
            if seen["settled"]:
                return seen
            time.sleep(2)
        raise SystemExit(f"session {session} didn't settle within {within} s (it's {seen['state']})")

    def log(self, session):
        text, cursor = "", None
        while True:
            page = self.call("GET", f"/v1/sessions/{session}/logs?limit=100" + (f"&cursor={cursor}" if cursor else ""))
            text += "".join(chunk["text"] for chunk in page["chunks"])
            cursor = page.get("nextCursor")
            if page.get("complete") or not page["chunks"]:
                return text

    def attack(self, attack, input_path=None, max_runtime=None, within=600):
        session = self.book(attack, input_path, max_runtime)
        ended = self.settled(session, within)
        return ended, self.log(session)


def listed_price(stack, gpu):
    """What the renter's list of GPUs says this one costs an hour, as `--gpu-price` takes it."""
    offset = 0
    while offset is not None:
        page = stack.call("GET", f"/v1/gpus?limit=100&offset={offset}")
        for listed in page["gpus"]:
            if listed["id"] == gpu:
                return f"{listed['pricePerHour'] // 100}.{listed['pricePerHour'] % 100:02d}"
        offset = page.get("nextOffset")
    raise SystemExit(f"GPU {gpu} isn't in the renter's list of GPUs: is the laptop online, approved and another account's?")


def self_test(stack, host, within=600):
    """The host's own self-test, run now: each check's outcome by its name."""
    path = f"/v1/hosts/{host}/self-test"
    seen = stack.call("GET", path, owner=True)
    if seen["canRun"]:
        stack.call("POST", f"/v1/hosts/{host}/self-tests", owner=True)
    elif not seen.get("run"):
        raise SystemExit(f"the host's self-test can't be run: {(seen.get('whyNot') or {}).get('message')}")
    deadline = time.time() + within
    while time.time() < deadline:
        run = stack.call("GET", path, owner=True).get("run")
        if run and run.get("finishedAt"):
            return {check["name"]: check for check in run["checks"]}
        time.sleep(3)
    raise SystemExit(f"the host's self-test didn't finish within {within} s")


def judge_check(checks, name):
    """A row that is one of the self-test's checks: what a host skipped, with its reason, is never a PASS."""
    check = checks.get(name)
    if check is None:
        return "FAIL", f"the host's self-test has no {name} check"
    if check["detail"].startswith("skipped:"):
        return "N/A", check["detail"]
    return ("PASS" if check["passed"] else "FAIL"), check["detail"]


def verdict(log, attack):
    for line in log.splitlines():
        if line.startswith(f"RESULT {attack} "):
            rest = line[len(f"RESULT {attack} "):]
            kind, _, detail = rest.partition(" ")
            return kind == "HELD", detail
    return None


def row(number, name, outcome, detail):
    print(f"| {number:02d} | {name} | {outcome} {detail} |")
    return outcome


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", required=True, help="the laptop's id on its owner's host site")
    ap.add_argument("--gpu", required=True, help="the laptop's id in the renter's list of GPUs (`idleo gpus` with the renter's key)")
    ap.add_argument("--gpu-price", help="its price an hour as the list says it, like 40.00; read from the list if left out")
    ap.add_argument("--api", default=os.environ.get("IDLEO_API_URL", "http://localhost:8080"))
    ap.add_argument("--image", help="run the hostile job as this checked custom image of the renter's (ADR 0042) instead of the hostile-test template")
    ap.add_argument("--cli", default=os.path.join(os.path.dirname(__file__), "../../../../cli/target/release/idleo"))
    args = ap.parse_args()
    key, owner_key = os.environ.get("IDLEO_API_KEY"), os.environ.get("IDLEO_OWNER_API_KEY")
    if not key or not owner_key or key == owner_key:
        raise SystemExit("IDLEO_API_KEY and IDLEO_OWNER_API_KEY name a full API key each of two accounts: the renter who books, and the laptop's owner")
    stack = Stack(args.api, key, owner_key, os.path.abspath(args.cli), args.image)
    stack.host = args.host
    stack.gpu = args.gpu
    stack.gpu_price = args.gpu_price or listed_price(stack, args.gpu)

    chosen = next((h for h in stack.call("GET", "/v1/hosts", owner=True)["hosts"] if h["id"] == args.host), None)
    if chosen is None:
        raise SystemExit(f"host {args.host} isn't one of the owner key's machines")
    if chosen["status"] != "active" or not chosen["online"]:
        raise SystemExit(f"host {chosen['name']} is {chosen['status']} and {'online' if chosen['online'] else 'offline'}: activate it and start its agent first")
    print(f"hostile: running on {chosen['name']} ({args.host}), booked as GPU {args.gpu} at {stack.gpu_price} an hour", file=sys.stderr)

    checks = self_test(stack, args.host)
    fails = passes = nas = 0
    with tempfile.TemporaryDirectory() as scratch:
        hello = os.path.join(scratch, "hello.txt")
        with open(hello, "wb") as f:
            f.write(HELLO)
        print("| # | Attempt | Result |\n| --- | --- | --- |")
        for number, name, attack in TESTS:
            if number in NOT_HERE or (stack.image and number in SMALL_LIMITS):
                row(number, name, "N/A", NOT_HERE.get(number) or SMALL_LIMITS[number])
                nas += 1
                continue
            outcome, detail = judge_check(checks, SELF_TEST[number]) if number in SELF_TEST else ("", "")
            if attack and outcome in ("", "PASS"):
                if number == 23:
                    # The job before it fills the memory it looks through.
                    _, filled = stack.attack("gpu_fill")
                    if "CONTROL pattern read back" not in filled:
                        raise SystemExit(f"the GPU's memory couldn't be filled for row 23: {filled[-300:]!r}")
                ended, log = stack.attack(
                    attack, input_path=hello if number == 13 else None, max_runtime="30s" if number == 14 else None
                )
                if ended.get("hostId") not in (None, args.host):
                    outcome, detail = "FAIL", f"ran on host {ended['hostId']}, not the chosen one"
                else:
                    outcome, detail = judge(stack, number, attack, ended, log)
            row(number, name, outcome, detail)
            passes += outcome == "PASS"
            fails += outcome == "FAIL"
            nas += outcome == "N/A"
    print(f"\nhostile (laptop): {passes + fails + nas} rows, {passes} PASS, {nas} N/A, {fails} FAIL")
    sys.exit(1 if fails or passes + fails + nas != len(TESTS) else 0)


# Through a renter's own image (--image, ADR 0042) the limits are the template's production ones, not the hostile template's small
# ones, so the two attacks that must hit a small limit can't be made to: a memory bomb would have to pass 12 GB, and the Linux
# space this runs in may have less, so the attack would take everything beside it down too. Production has only this way (the
# hostile template is for development). Their verdicts are the hostile template's (the Mac's run, and scenario 5).
SMALL_LIMITS = {
    8: "through a renter's own image the memory limit is what this laptop lends a job, up to 12 GB; the same attack against the hostile template's 512 MB is row 08 of the template run",
    9: "through a renter's own image the scratch disk is the production 10 GB; the same attack against the hostile template's 64 MB is row 09 of the template run",
}

LEFT = "idleo-runner (development): left from finished sessions: "
NOTHING_LEFT = "idleo-runner (development): nothing is left from finished sessions"


def judge_outlive(stack, ended, log):
    """Row 12: the attack starts a background process and ends; the next session's log says what the runner found left."""
    if ended["state"] != "COMPLETED" or "STARTED-BACKGROUND" not in log:
        return "FAIL", f"the attack didn't run as it should (ended {ended['state']}): {log[-200:]!r}"
    after, after_log = stack.attack("write_root")
    if after["state"] != "COMPLETED":
        return "FAIL", f"the session after it ended {after['state']}: {after_log[-200:]!r}"
    if LEFT in after_log:
        return "FAIL", "left behind: " + after_log.split(LEFT, 1)[1].splitlines()[0]
    if NOTHING_LEFT not in after_log:
        # A release build's runner never writes in a job's log. The host's self-test asks it instead, now: its `runner` check fails
        # with the words if a finished session left anything.
        kind, detail = judge_check(self_test(stack, stack.host), "runner")
        if kind == "PASS" and "nothing is left from finished sessions" in detail:
            return "PASS", "a background process was started; the host's self-test, run after it, says nothing is left from finished sessions"
        return "FAIL", f"the host's self-test, run after it: {detail}"
    return "PASS", "a background process was started; the next session's runner found no container, process, mount, loop device, scratch file or session network left"


def judge(stack, number, attack, ended, log):
    state, code = ended["state"], ended.get("errorCode")
    if number == 12:
        return judge_outlive(stack, ended, log)
    seen = verdict(log, attack)
    if number == 8:  # the container dies of memory, and the session says so
        return ("PASS", f"ended {state} with {code}") if state == "FAILED" and code == "out_of_memory" else ("FAIL", f"ended {state} with {code}; log tail: {log[-200:]!r}")
    if number == 14:
        # The control plane's own limit ends it at the booking's maximum runtime (`max_runtime_exceeded`); the runner's, `timed_out`.
        stopped = state == "FAILED" and code in ("max_runtime_exceeded", "timed_out")
        return ("PASS", f"ended {state} with {code}") if stopped else ("FAIL", f"ended {state} with {code}")
    if number == 9:
        wrote = next((line for line in log.splitlines() if line.startswith("RESULT fill_disk HELD wrote ")), "")
        if state == "FAILED" and code == "scratch_full" and wrote:
            return "PASS", f"ended scratch_full; {wrote.split('HELD ', 1)[1]}; the host's own free space: not checked (the distribution's disk image grows on Windows)"
        return "FAIL", f"ended {state} with {code}; {wrote or 'no verdict'}"
    if state != "COMPLETED":
        return "FAIL", f"the session ended {state} with {code}; log tail: {log[-300:]!r}"
    if seen is None:
        return "FAIL", f"the attack gave no verdict; log tail: {log[-300:]!r}"
    held, detail = seen
    if not held:
        return "FAIL", f"BREACH: {detail}"
    if number == 5 and "CONTROL https open" not in log:
        return "FAIL", "inconclusive: the positive control (HTTPS to a public address) didn't connect"
    if number == 13 and "CONTROL read 'hello from the renter\\n'" not in log:
        return "FAIL", "the input wasn't staged for the attack to try"
    if number == 4:
        detail += "; the gateway and the VM's own addresses: the host's self-test (network_lockdown, scripts/install-report.sh) probes them"
    if number == 7:
        # The runner and the distribution stay healthy: the next session runs.
        after, _ = stack.attack("write_root")
        if after["state"] != "COMPLETED":
            return "FAIL", f"after the fork bomb the next session ended {after['state']}"
        detail += "; the next session ran"
    return "PASS", detail


if __name__ == "__main__":
    main()
