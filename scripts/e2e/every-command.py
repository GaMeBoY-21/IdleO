"""Every command of the CLI against the live stack (scripts/e2e/agent-online.sh's CLI scenario), as a person and as a script
would use it: its help, what it prints, its --json (JSON and nothing else), its errors in plain words, and its exit codes.

    every-command.py IDLEO SESSION

IDLEO is the built command, signed in; SESSION one of the account's sessions that completed. The commands are read from the
CLI itself, so one that's added without a line here fails. Signing in and out, making a key and a whole `run` are the
scenario's own; `docs` is hidden.
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import tempfile
import time
import uuid
from pathlib import Path

NOBODYS = str(uuid.uuid4())
PROBLEMS: list[str] = []
#: What the scenario around this does, each end to end.
ELSEWHERE = {"login", "logout", "run", "keys create", "keys revoke"}


def idleo(*args: str, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.argv[1], *args],
        capture_output=True,
        text=True,
        timeout=120,
        stdin=subprocess.DEVNULL,
        env={**os.environ, "NO_COLOR": "1", **(env or {})},
        check=False,
    )


def wrong(what: str, done: subprocess.CompletedProcess[str]) -> None:
    PROBLEMS.append(f"{what} (exit {done.returncode}): {(done.stdout + done.stderr).strip()[:300]!r}")


def words(text: str, what: str, done: subprocess.CompletedProcess[str]) -> None:
    """Read by a person: no code, nothing missing, no Rust showing."""
    # A state the API has is in JSON alone; ids, file names and flags have marks of their own.
    plain = re.sub(r"`[^`]*`|--[\w-]+|\S+\.\w+|\S*/\S*", " ", text)
    if re.search(r"\b(None|null|Some\(|unwrap|panicked|RUST_BACKTRACE)\b|\b[A-Z]{2,}_[A-Z_]+\b", plain):
        wrong(f"{what} prints what a person can't read", done)


def commands() -> dict[str, str]:
    """Each command's path and its own help."""
    found: dict[str, str] = {}

    def look(path: list[str]) -> None:
        done = idleo(*path, "--help")
        if done.returncode != 0 or done.stderr:
            wrong(f"{' '.join(path)} --help", done)
        listed = re.search(r"^Commands:\n((?:  .*\n?)+)", done.stdout, re.M)
        if path:
            found[" ".join(path)] = done.stdout
        for name in re.findall(r"^  ([a-z-]+)", listed.group(1), re.M) if listed else []:
            if name != "help":
                look([*path, name])

    look([])
    return found


def succeeds(*args: str, says: str = "") -> dict | list | None:
    """Works for a person, and the same for a script: JSON, whole, and nothing else. A command that changes something
    can't be asked twice of one thing: it's tried with `for_a_person` and `for_a_script`, each on a thing of its own."""
    for_a_person(*args, says=says)
    return for_a_script(*args)


def for_a_person(*args: str, says: str = "") -> None:
    called = "idleo " + " ".join(args)
    done = idleo(*args)
    if done.returncode != 0:
        wrong(called, done)
    words(done.stdout, called, done)
    if not done.stdout.strip() and not done.stderr.strip():
        wrong(f"{called} says nothing", done)
    if says and says not in done.stdout:
        wrong(f"{called} doesn't say {says!r}", done)


def for_a_script(*args: str) -> dict | list | None:
    called = "idleo " + " ".join(args)
    scripted = idleo("--json", *args)
    if scripted.returncode != 0:
        wrong(f"{called} --json", scripted)
    try:
        return json.loads(scripted.stdout)
    except json.JSONDecodeError:
        wrong(f"{called} --json isn't JSON", scripted)
        return None


def refuses(exit_code: int, *args: str, env: dict[str, str] | None = None) -> None:
    """Fails with its exit code, in words on stderr; with --json, with an error a script can read."""
    called = "idleo " + " ".join(args)
    done = idleo(*args, env=env)
    if done.returncode != exit_code:
        wrong(f"{called} should exit {exit_code}", done)
    if not done.stderr.strip() or done.stdout.strip():
        wrong(f"{called} should say what's wrong on stderr alone", done)
    words(done.stderr, called, done)
    if exit_code != 2:
        scripted = idleo("--json", *args, env=env)
        said = scripted.stdout.strip() or scripted.stderr.strip()
        try:
            error = json.loads(said.splitlines()[-1] if said else "")
            if error["exit"] != exit_code or not error["error"]:
                wrong(f"{called} --json's error is another", scripted)
        except (json.JSONDecodeError, KeyError, TypeError):
            wrong(f"{called} --json doesn't give its error as JSON", scripted)


def booked(template: str) -> str:
    """A session of its own to watch, stop or cancel."""
    done = idleo("--json", "run", template, "--max-spend", "20", "--detach")
    if done.returncode != 0:
        wrong(f"idleo run {template} --detach", done)
        sys.exit("\n".join(PROBLEMS))
    return json.loads(done.stdout)["id"]


def reaches(session: str, what: str, seconds: int = 120) -> None:
    """Waits until the session is running (`what` RUNNING) or has ended and settled (`what` settled)."""
    for _ in range(seconds):
        now = json.loads(idleo("--json", "status", session).stdout)
        if (now["state"] == "RUNNING") if what == "RUNNING" else now["settled"]:
            return
        time.sleep(1)
    PROBLEMS.append(f"session {session} isn't {what} after {seconds} s (it's {now['state']})")
    sys.exit("\n".join(PROBLEMS))


def main() -> None:
    session = sys.argv[2]
    found = commands()
    tried: set[str] = set()

    def each(name: str, *calls: tuple[str, ...]) -> None:
        tried.add(name)
        for call in calls:
            succeeds(*name.split(), *call)

    each("whoami", ())
    each("credit", ())
    each("credit history", (), ("--limit", "1"))
    each("templates", ())
    each("templates show", ("fine-tune-simulated",), ("custom-image",))
    each("gpus", ())
    each("quote", ("long-run", "--max-spend", "20"), ("long-run", "--max-spend", "12.50", "--max-price", "30", "--max-runtime", "10m"))
    each("ls", (), ("--all",), ("--all", "--state", "completed", "--limit", "1"))
    each("status", (session,))
    each("logs", (session,), (session, "--follow"))
    each("watch", (session,))
    each("outputs", (session,))
    each("rate", (session, "5", "--comment", "Quick"))
    each("usage", ())
    each("notifications", (), ("--limit", "1"), ("--read",))
    each("keys", ())
    each("images", ())

    files = succeeds("files")
    tried |= {"files", "files show", "files delete"}
    listed = files.get("uploads", []) if isinstance(files, dict) else files or []
    if listed:
        succeeds("files", "show", listed[0]["id"])
    else:
        PROBLEMS.append("idleo files lists nothing, though a run uploaded two")

    # Stopping and reporting change what they're asked of, so a person and a script each have a session of their own:
    # two long runs one after the other (the second waits for the first's GPU), and the completed session and the
    # first long run for the two reports, each one ended.
    tried |= {"stop", "cancel", "report", "reports"}
    stopped = booked("long-run")
    reaches(stopped, "RUNNING")
    refuses(1, "cancel", stopped)
    for_a_person("stop", stopped, "--no-checkpoint")
    reaches(stopped, "settled")
    second = booked("long-run")
    reaches(second, "RUNNING")
    for_a_script("stop", second, "--no-checkpoint")
    for_a_person("report", session, "--reason", "slow", "--details", "Slower than last week")
    for_a_script("report", stopped, "--reason", "slow", "--details", "Stopped early")
    succeeds("reports", says="low")

    # What isn't there, isn't theirs or isn't an id: plain words, and the code a script branches on.
    for name in ("status", "logs", "watch", "stop", "cancel", "outputs"):
        refuses(1, name, NOBODYS)
        refuses(2, name)
    refuses(1, "rate", NOBODYS, "4")
    refuses(1, "report", NOBODYS, "--reason", "slow")
    refuses(1, "files", "show", NOBODYS)
    refuses(1, "files", "delete", NOBODYS)
    # This computer's key may end only itself (ADR 0088), so any other id wants a browser's sign-in, whoever's it is.
    refuses(5, "keys", "revoke", NOBODYS)
    tried |= {"images submit", "images show", "images vulnerabilities", "images remove"}
    refuses(1, "images", "show", NOBODYS)
    refuses(1, "images", "vulnerabilities", NOBODYS)
    refuses(1, "images", "remove", NOBODYS)
    refuses(1, "images", "submit", "docker.io/library/python:3.13")
    refuses(2, "rate", session, "6")
    refuses(2, "quote", "no-such-template")
    refuses(2, "quote", "long-run")  # it has no usual budget, so it needs --max-spend
    refuses(2, "quote", "long-run", "--max-spend", "lots")
    refuses(2, "quote", "long-run", "--max-runtime", "soon")
    refuses(2, "quote", "long-run", "--param", "nonsense")
    refuses(2, "quote", "long-run", "--gpu-memory", "big")
    refuses(2, "no-such-command")
    refuses(2, "ls", "--no-such-flag")

    # Not signed in, a made-up key, and nobody answering, whatever the command.
    with tempfile.TemporaryDirectory() as empty:
        nobody = {"IDLEO_CONFIG_DIR": empty, "IDLEO_NO_KEYCHAIN": "1"}
        for call in (("whoami",), ("credit",), ("ls",), ("files",), ("keys",), ("usage",), ("quote", "long-run")):
            refuses(5, *call, env=nobody)
        refuses(5, "whoami", env={**nobody, "IDLEO_API_KEY": "idleo_not_a_real_key"})
        refuses(7, "whoami", env={**nobody, "IDLEO_API_KEY": "idleo_" + "a" * 52, "IDLEO_API_URL": "http://127.0.0.1:9"})

    for name in sorted(found.keys() - tried - ELSEWHERE):
        PROBLEMS.append(f"idleo {name} isn't tried: add it to {Path(__file__).name}")
    for name, text in found.items():
        if re.search(r"^  (<\w+>|-\S.*>)\s*$", text, re.M):
            PROBLEMS.append(f"idleo {name} --help has an argument with no words")
    if PROBLEMS:
        sys.exit("\n".join(PROBLEMS))
    print(len(found))


if __name__ == "__main__":
    main()
