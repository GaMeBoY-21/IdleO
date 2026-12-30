#!/usr/bin/env python3
"""The renter of scripts/e2e/timed-upload.sh: uploads a small code folder and one file of random bytes with the SDK,
rents as a person would as soon as renting opens, and prints when each thing happened, counted from the moment the
upload started (ADR 0104).

    timed-upload.py WORK_DIR --size-mb N [--whole]

`--whole` sends each file as one, as before pieces, and rents once the upload is ready. The API and the key come from
IDLEO_API_URL and IDLEO_API_KEY. It prints no key and no link.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import sys
import threading
import time
from pathlib import Path
from typing import Any

import idleo._upload as sdk_upload
from idleo import Client
from idleo.errors import UploadNotReady

TEMPLATE = "run-your-code"
COMMAND = 'sha256sum "$SESSION_INPUT_DATA_DIR"/big.bin'
#: How often the renter's page asks whether renting has opened, and how often this looks at the session.
QUOTE_EVERY = 5.0
LOOK_EVERY = 2.0


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("work", type=Path)
    parser.add_argument("--size-mb", type=int, required=True)
    parser.add_argument("--whole", action="store_true")
    args = parser.parse_args()

    code, data = args.work / "code", args.work / "data"
    code.mkdir(parents=True, exist_ok=True)
    data.mkdir(parents=True, exist_ok=True)
    (code / "readme.txt").write_text("The job is the command: it says what the big file holds.\n")
    digest = hashlib.sha256()
    with (data / "big.bin").open("wb") as out:
        for _ in range(args.size_mb):
            block = os.urandom(1_000_000)
            digest.update(block)
            out.write(block)
    code_bytes = sum(file.stat().st_size for file in code.iterdir())

    opened: list[str] = []
    real_open = sdk_upload.Uploader._open

    def open_and_note(self: Any, fingerprint: str, specs: Any) -> Any:
        result = real_open(self, fingerprint, specs)
        opened.append(str(result[0].upload.id))
        return result

    sdk_upload.Uploader._open = open_and_note  # type: ignore[method-assign]
    if args.whole:
        real_request = sdk_upload.CreateUploadRequest
        sdk_upload.CreateUploadRequest = lambda **fields: real_request(**{**fields, "layout": None})  # type: ignore[assignment,misc]

    client = Client()
    times: dict[str, float] = {}
    started = time.monotonic()

    def mark(what: str) -> None:
        if what not in times:
            times[what] = time.monotonic() - started
            print(f"  {clock(times[what])}  {what}", flush=True)

    mark("upload started")
    code_id = client.uploads.upload(code, progress=False)
    failed: list[BaseException] = []

    def send() -> None:
        try:
            client.uploads.upload(data, progress=False)
            mark("last piece in storage")
        except BaseException as error:  # told by the main thread
            failed.append(error)

    before = len(opened)
    sender = threading.Thread(target=send, daemon=True)
    sender.start()

    def check() -> None:
        if failed:
            raise SystemExit(f"the upload failed: {failed[0]}")

    while len(opened) <= before:
        check()
        time.sleep(0.2)
    inputs = {"code": code_id, "data": opened[before]}
    asked: dict[str, Any] = {"inputs": inputs, "params": {"command": COMMAND}, "max_spend_paise": 20_000}

    if args.whole:
        sender.join()
        check()
        mark("renting opened")
    else:
        said = None
        while True:
            check()
            arriving = client.sessions.quote(TEMPLATE, **asked).arriving
            if arriving is None or arriving.opens_in_seconds == 0:
                break
            if said is None and arriving.opens_in_seconds is not None:
                said = arriving.opens_in_seconds
                page = f"you can rent in about {max(1, -(-said // 60))} min"
                print(f"  {clock(time.monotonic() - started)}  (the page says: {page})")
            time.sleep(QUOTE_EVERY)
        mark("renting opened")

    while True:
        check()
        try:
            session = client.sessions.create(TEMPLATE, **asked)
            break
        except UploadNotReady:
            # Renting closed again between the quote and the booking: the line's speed is what's been seen.
            time.sleep(QUOTE_EVERY)
    mark("booked")

    total = code_bytes + args.size_mb * 1_000_000
    while True:
        check()
        session.refresh()
        seen = client._transport.call("GET", f"/v1/sessions/{session.id}", retry=True).json()
        copied = (seen.get("filesDownload") or {}).get("doneBytes", 0)
        if copied > code_bytes:
            mark("first piece on laptop")
        if copied >= total:
            mark("last piece on laptop")
        if session.state in ("RUNNING", "UPLOADING_OUTPUTS", "COMPLETED"):
            mark("last piece on laptop")
            mark("job started")
            break
        if session.settled:
            raise SystemExit(f"the session ended {session.state} ({session.error_code}) before the job started")
        time.sleep(LOOK_EVERY)

    session.wait(timeout=600, progress=False)
    sender.join()
    check()
    if not any(digest.hexdigest() in line for line in session.logs(progress=False)):
        raise SystemExit("the job's log doesn't have the file's SHA-256")
    print(f"  the job read the file's SHA-256 as it was made: {digest.hexdigest()[:16]}…")
    order = [
        "upload started",
        "renting opened",
        "booked",
        "first piece on laptop",
        "last piece in storage",
        "last piece on laptop",
        "job started",
    ]
    print("\n| step | after the upload started |\n| --- | --- |")
    for what in order:
        print(f"| {what} | {clock(times[what]) if what in times else 'not seen'} |")


def clock(seconds: float) -> str:
    minutes, rest = divmod(round(seconds), 60)
    return f"{minutes}:{rest:02d}"


if __name__ == "__main__":
    sys.exit(main())
