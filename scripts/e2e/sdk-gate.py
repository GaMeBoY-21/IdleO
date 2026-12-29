"""The Python SDK's gate (ADR 0030), run by scripts/e2e/agent-online.sh against the live stack as a person would use it:
a plain script, with the key `idleo login` stored (nothing passed in), a model folder and examples uploaded, the
simulated fine-tune booked with a preset, its logs followed live, and the adapter downloaded; then every other public method
once, so one that's added without being tried here fails.

    sdk-gate.py WORK_DIR EXPECTED_EMAIL

WORK_DIR holds my-model/ and train.jsonl, which the command line's scenario made. One JSON line goes to stdout for the
script to check against the API and the ledger; progress goes to stderr.
"""

from __future__ import annotations

import functools
import json
import sys
import tempfile
import time
import uuid
from pathlib import Path

import idleo
from idleo import Client, errors
from idleo._events import SessionEvent
from idleo.outputs import Outputs
from idleo.session import Session


class Tried:
    """Which of a class's public methods and properties have been used: what `missed` names hasn't."""

    def __init__(self, *classes: type) -> None:
        self.classes = classes
        self.used: set[str] = set()
        for kind in classes:
            for name, member in list(vars(kind).items()):
                if name.startswith("_"):
                    continue
                if isinstance(member, property) and member.fget:
                    setattr(kind, name, property(self._noting(kind, name, member.fget), member.fset, member.fdel, member.__doc__))
                elif callable(member):
                    setattr(kind, name, self._noting(kind, name, member))

    def _noting(self, kind: type, name: str, call):  # noqa: ANN001, ANN202
        @functools.wraps(call)
        def noting(*args, **kwargs):  # noqa: ANN002, ANN003, ANN202
            self.used.add(f"{kind.__name__}.{name}")
            return call(*args, **kwargs)

        return noting

    def missed(self) -> list[str]:
        every = {f"{kind.__name__}.{name}" for kind in self.classes for name in vars(kind) if not name.startswith("_")}
        return sorted(every - self.used)


def everything_else(client: Client, s: Session) -> None:
    """Each method the fine-tune didn't need, once, with the answer a person would expect."""
    credit = client.credit()
    history = client.credit_history(limit=3)
    assert 0 < len(history) <= 3, "the credit history is empty"
    assert client.usage().currency == credit.currency, "the month's usage is in another currency"
    assert client.availability() is not None
    listed = client.gpus(sort="price")
    assert listed and all(one.price_per_hour > 0 and one.gpu_memory_mb > 0 for one in listed), "no GPU to pick from"
    assert [one.price_per_hour for one in listed] == sorted(one.price_per_hour for one in listed), "not by price"
    assert idleo.format_money(credit.available_paise, credit.currency).startswith("₹")

    mine = client.me().username
    if mine:
        assert client.username_available(mine).status.value == "yours", "your own username isn't yours"
    assert client.username_available("not a name!").status.value == "invalid", "a name with spaces was allowed"

    template = client.templates.get("long-run")
    assert template.id in [one.id for one in client.templates.list()]
    upload = client.uploads.list(limit=1)[0]
    assert client.uploads.get(upload.id).upload.id == upload.id
    assert next(client.uploads.iter()).id == upload.id
    scrap = Path(tempfile.mkdtemp()) / "scrap.txt"
    scrap.write_text("scrap")
    made = client.uploads.upload(scrap, progress=False)
    client.uploads.delete(made)
    assert client.uploads.get(made).upload.status.value == "deleted", "a deleted upload isn't marked deleted"

    assert client.sessions.get(s.id).id == s.id
    assert s.id in [one.id for one in client.sessions.list(limit=10)]
    assert next(client.sessions.iter(active=False)).settled in (True, False)
    quote = client.sessions.quote("long-run", max_spend_paise=20_00)
    assert quote.hold_paise > 0
    s.refresh()
    s.raise_unless_completed()
    assert s.settled and s.currency == "INR" and s.cost_paise >= s.charged_paise > 0 and s.max_spend_paise == 200_00
    assert s.error_code is None and s.why_ended() is None and s.gpu is not None
    assert s.started_at is not None and s.ended_at is not None and s.started_at < s.ended_at
    assert s.rate(4, "Good").stars == 4 and s.rating().stars == 4

    # One to stop, and one to cancel or, if a host was quicker, to stop as well.
    long = client.sessions.create("long-run", max_spend_paise=20_00)
    for event in long.events():
        if isinstance(event, SessionEvent) and event.session.state == "RUNNING":
            break
    long.stop(checkpoint_first=False)
    long.wait(progress=False, check=False)
    assert long.settled or long.state != "RUNNING", long.state
    waiting = client.sessions.create("long-run", max_spend_paise=20_00)
    try:
        waiting.cancel()
    except errors.IdleoError:
        waiting.stop(checkpoint_first=False)

    report = s.report("slow", "Slower than last week")
    assert client.reports.get(report.id).id == report.id
    assert next(client.reports.iter()).id == client.reports.list(limit=1)[0].id
    try:
        client.reports.create(s.id, "slow")
        raise AssertionError("a session was reported twice")
    except errors.IdleoError:
        pass

    inbox = client.notifications.list(limit=5)
    assert inbox and next(client.notifications.iter()).id == inbox[0].id, "no word of the session that ended"
    assert client.notifications.mark_read(inbox[0], and_older=True) == 0, "and everything older was read"

    allowed, why = client.images.can_use()
    assert allowed or why, "images can't be used, and it doesn't say why"
    assert client.images.list() == []
    for call in (client.images.get, client.images.remove):
        try:
            call(uuid.uuid4())
            raise AssertionError("an image nobody has was found")
        except errors.NotFound:
            pass
    try:
        client.images.submit("docker.io/library/python:3.13")
        raise AssertionError("an image was taken with no verified PAN")
    except errors.IdleoError as refused:
        assert str(refused), "refused with no words"


def main(work: Path, email: str) -> None:
    client = Client()
    tried = Tried(
        Client,
        Session,
        Outputs,
        *(type(part) for part in (client.templates, client.uploads, client.sessions)),
        *(type(part) for part in (client.reports, client.notifications, client.images)),
    )

    # Signed in with the command line's stored key, and the live API's problems are the SDK's exceptions.
    assert client.me().email == email, "the stored key signs in as somebody else"
    assert idleo.rupees(client.credit().available_paise).startswith("₹"), "credit isn't rupees"
    try:
        client.sessions.get(uuid.uuid4())
        raise AssertionError("a session nobody has was found")
    except errors.NotFound:
        pass
    try:
        Client(api_key="idleo_not_a_real_key").me()
        raise AssertionError("a made-up key signed in")
    except errors.Unauthenticated as error:
        assert error.exit_code == 5
    try:
        client.sessions.run("no-such-template")
        raise AssertionError("an unknown template was booked")
    except errors.UsageError as error:
        assert error.exit_code == 2

    started = time.monotonic()
    s = client.sessions.run(
        "fine-tune-simulated",
        inputs={"model": work / "my-model", "data": work / "train.jsonl"},
        presets={"thoroughness": "standard"},
        max_spend_paise=200_00,
    )
    booked = time.monotonic() - started
    to_running = None
    for event in s.events():
        if isinstance(event, SessionEvent) and event.session.state == "RUNNING":
            to_running = time.monotonic() - started
            break
    lines = []
    for line in s.logs(follow=True):
        print(line, file=sys.stderr)
        lines.append(line)
    s.wait()
    assert s.state == "COMPLETED", s.state
    assert any("saving the adapter" in line for line in lines), "the log never said it saved the adapter"

    listed = s.outputs.list()
    sizes = {f.path: f.size_bytes for f in listed}
    out = work / "sdk-out"
    downloaded = s.outputs.download(out)
    adapter = out / "adapter_model.safetensors"
    assert adapter in downloaded, "the adapter wasn't downloaded"
    assert adapter.stat().st_size == sizes["adapter_model.safetensors"], "the adapter's size differs from the list's"

    everything_else(client, s)
    client.close()
    # `forget` is `run`'s own, for an upload a refused booking left behind.
    missed = [name for name in tried.missed() if name != "Uploads.forget"]
    assert not missed, f"public, and never tried here: {missed}"

    print(
        json.dumps(
            {
                "session": s.id,
                "state": s.state,
                "chargedPaise": s.charged_paise,
                "bookedSeconds": round(booked, 1),
                "toRunningSeconds": round(to_running, 1) if to_running is not None else None,
                "adapterBytes": adapter.stat().st_size,
                "listedBytes": sizes["adapter_model.safetensors"],
                "logLines": len(lines),
                "listed": sorted(sizes),
            }
        )
    )


if __name__ == "__main__":
    main(Path(sys.argv[1]), sys.argv[2])
