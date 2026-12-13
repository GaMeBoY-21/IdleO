#!/usr/bin/env python3
# Keeps the server's system and access logs for 180 days on the server itself, in Bengaluru, as India's CERT-In directions
# ask (docs/runbooks/server-logs.md): what the system journal holds (k3s, the kernel and its firewall, SSH, Tailscale) and
# what every pod prints (Traefik's access log among them), appended each minute to a file a day under /var/log/idleo/,
# compressed once the day is over and deleted once it is more than 180 days old. Kubelet rotates a pod's log at 10 MB and
# journald by size, so neither keeps anything for long by itself. Run by idleo-keep-logs.timer; it says nothing unless
# something is wrong. The Kubernetes API's audit log keeps its own 180 days (deploy/k3s/server/config.yaml).
import datetime
import gzip
import hashlib
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys

ARCHIVE = pathlib.Path(os.environ.get("LOGS_DIRECTORY", "/var/log/idleo"))
STATE = pathlib.Path(os.environ.get("STATE_DIRECTORY", "/var/lib/idleo-logs"))
PODS = pathlib.Path("/var/log/pods")
KEEP_DAYS = 180
# A container's live log (0.log, for its first run) and the one kubelet has just rotated (0.log.20261213-101500).
LIVE_OR_ROTATED = re.compile(r"^\d+\.log(\.\d{8}-\d{6})?$")


def today() -> datetime.date:
    return datetime.datetime.now(datetime.timezone.utc).date()


def append(kind: str, lines: bytes) -> None:
    if lines:
        folder = ARCHIVE / kind
        folder.mkdir(mode=0o700, exist_ok=True)
        with open(folder / f"{today().isoformat()}.log", "ab") as out:
            out.write(lines)


def journal() -> None:
    """Everything the journal has written since the last turn: --cursor-file starts after it and moves it on."""
    lines = subprocess.run(
        ["journalctl", "--no-pager", "--quiet", "--utc", "-o", "short-iso-precise", f"--cursor-file={STATE / 'journal.cursor'}"],
        check=True,
        capture_output=True,
    ).stdout
    append("journal", lines)


def pods() -> None:
    """
    Each pod log's new whole lines since the last turn. A file is known by its inode and its first line, so the part kubelet
    has just renamed away is still read to its end; a file seen for the first time is read from its start.
    """
    state_file = STATE / "pods.json"
    known = json.loads(state_file.read_text()) if state_file.exists() else {}
    seen = {}
    taken = []
    # The part kubelet has just rotated away before the live file, so a container's lines stay in order.
    for path in sorted(PODS.glob("*/*/*.log*"), key=lambda each: (str(each.parent), each.name.endswith(".log"), each.name)):
        if not LIVE_OR_ROTATED.match(path.name):
            continue  # kubelet's .gz copies, of what was read before it rotated them, and anything half written
        try:
            with open(path, "rb") as log:
                first = log.readline(4096)
                if not first.endswith(b"\n"):
                    continue  # not one whole line yet
                key = f"{os.fstat(log.fileno()).st_ino}:{hashlib.sha256(first).hexdigest()[:16]}"
                offset = known.get(key, 0)
                log.seek(offset)
                data = log.read()
        except FileNotFoundError:
            continue
        whole = data[: data.rfind(b"\n") + 1]
        seen[key] = offset + len(whole)
        if whole:
            namespace, pod = path.parent.parent.name.split("_")[:2]
            prefix = f"{namespace}/{pod}/{path.parent.name} ".encode()
            taken.append(b"".join(prefix + line + b"\n" for line in whole.splitlines()))
    append("pods", b"".join(taken))
    fresh = state_file.with_suffix(".tmp")
    fresh.write_text(json.dumps(seen))
    os.replace(fresh, state_file)


def tidy() -> None:
    """Yesterday's files and older compressed; a day more than 180 days old deleted."""
    now = today()
    for folder in (ARCHIVE / "journal", ARCHIVE / "pods"):
        if not folder.exists():
            continue
        for plain in folder.glob("*.log"):
            if datetime.date.fromisoformat(plain.stem) < now:
                with open(plain, "rb") as source, gzip.open(f"{plain}.gz.tmp", "wb") as target:
                    shutil.copyfileobj(source, target)
                os.replace(f"{plain}.gz.tmp", f"{plain}.gz")
                plain.unlink()
        for packed in folder.glob("*.log.gz"):
            if (now - datetime.date.fromisoformat(packed.name[:10])).days > KEEP_DAYS:
                packed.unlink()


def main() -> int:
    os.umask(0o077)
    ARCHIVE.mkdir(mode=0o700, parents=True, exist_ok=True)
    STATE.mkdir(mode=0o700, parents=True, exist_ok=True)
    failed = False
    for step in (journal, pods, tidy):
        try:
            step()
        except Exception as error:  # one part failing must not stop the others keeping theirs
            print(f"keep-logs: {step.__name__}: {error}", file=sys.stderr)
            failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
