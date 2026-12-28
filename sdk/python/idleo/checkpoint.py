"""Save a job's progress so it can carry on on another laptop (IdleO checkpoint contract, version 1). No dependencies,
and the same code runs outside IdleO, where checkpoints go into ./checkpoints.

    from idleo import checkpoint

    start = checkpoint.latest()                 # None on a first run
    step = load(start) if start else 0
    for step in range(step, STEPS):
        train()
        if checkpoint.every(5):                 # every 5 minutes, and whenever IdleO asks
            write(work, step)                   # your own files, into a folder of your own
            checkpoint.save(work, step=step + 1)
        if checkpoint.should_stop():            # asked to stop: you've just saved, so leave
            break

Call `every` or `should_stop` once inside your loop: from then on a SIGTERM asks the job to stop instead of killing it,
and there's about a minute to save.
"""

from __future__ import annotations

import json
import math
import os
import shutil
import signal
import sys
import threading
import time
from collections.abc import Callable
from pathlib import Path
from types import FrameType
from typing import Any

__all__ = ["CONTRACT", "every", "latest", "save", "should_stop"]

CONTRACT = 1
_DONE = "_DONE"
_ABOUT = "idleo-checkpoint.json"
_FRAMEWORKS = ("torch", "transformers", "lightning", "pytorch_lightning", "accelerate", "peft", "trl", "jax")

_stop = threading.Event()
_listening = False
_last = time.monotonic()
_asked: int | None = None


def _folder() -> Path:
    return Path(os.environ.get("SESSION_CHECKPOINT_DIR") or "checkpoints")


def _numbered(folder: Path) -> list[tuple[int, Path]]:
    if not folder.is_dir():
        return []
    return sorted((int(p.name), p) for p in folder.iterdir() if p.name.isascii() and p.name.isdigit() and p.is_dir())


def save(path: str | os.PathLike[str], step: int | None = None) -> Path:
    """Saves a checkpoint: a copy of the folder (or file) at `path`, complete or not there at all.
    Returns the checkpoint's folder."""
    source = Path(path)
    if not source.exists():
        raise FileNotFoundError(f"there's nothing to save at {source}")

    def copy(building: Path) -> None:
        if source.is_dir():
            shutil.copytree(source, building, ignore=shutil.ignore_patterns(_DONE), dirs_exist_ok=True)
        else:
            shutil.copy2(source, building / source.name)

    return _build(copy, step)


def _build(write: Callable[[Path], None], step: int | None) -> Path:
    """A checkpoint of whatever `write` puts into the folder it's given."""
    folder = _folder()
    folder.mkdir(parents=True, exist_ok=True)
    number = max((n for n, _ in _numbered(folder)), default=0) + 1
    # Built under a name that isn't a number, which nothing reads, then renamed into place.
    building = folder / f".saving-{os.getpid()}"
    shutil.rmtree(building, ignore_errors=True)
    building.mkdir()
    write(building)
    (building / _ABOUT).write_text(json.dumps(_about(step)), encoding="utf-8")
    (building / _DONE).write_bytes(b"")
    target = folder / str(number)
    os.replace(building, target)
    return target


def latest() -> Path | None:
    """The folder to carry on from: the newest checkpoint this run saved, else the one IdleO brought from the run
    before. None when there's neither: start from the beginning."""
    for _, folder in reversed(_numbered(_folder())):
        if (folder / _DONE).is_file():
            return folder
    resume = os.environ.get("SESSION_RESUME_DIR")
    if resume and Path(resume).is_dir() and any(Path(resume).iterdir()):
        return Path(resume)
    return None


def should_stop() -> bool:
    """Whether the job has been asked to stop (SIGTERM): save, then exit."""
    _listen()
    return _stop.is_set()


def every(minutes: float | None = None) -> bool:
    """Whether it's time to save: `minutes` have passed since the last time this said so (IdleO's interval when not
    given), IdleO asked for a checkpoint now, or the job was asked to stop."""
    global _last
    if minutes is None:
        minutes = float(os.environ.get("SESSION_CHECKPOINT_INTERVAL") or 300) / 60
    now = time.monotonic()
    # Both looked at every time, so that neither one's news is left for later.
    stopping = should_stop()
    asked = _asked_to_save()
    if stopping or asked or now - _last >= minutes * 60:
        _last = now
        return True
    return False


def _asked_to_save() -> bool:
    """Once for each time the file IdleO asks with appears."""
    global _asked
    path = os.environ.get("SESSION_SAVE_NOW_FILE")
    if not path:
        return False
    try:
        made = os.stat(path).st_mtime_ns
    except OSError:
        _asked = None
        return False
    if made == _asked:
        return False
    _asked = made
    return True


def _listen() -> None:
    global _listening
    if _listening or threading.current_thread() is not threading.main_thread():
        return
    _listening = True
    previous = signal.getsignal(signal.SIGTERM)

    def stop(number: int, frame: FrameType | None) -> None:
        _stop.set()
        # A framework's own handler still hears it.
        if callable(previous):
            previous(number, frame)

    signal.signal(signal.SIGTERM, stop)


def _about(step: int | None) -> dict[str, Any]:
    """What's written beside a checkpoint, for its session's page and for finding a GPU it fits. Only what the program
    has already loaded is asked: nothing is imported."""
    about: dict[str, Any] = {"contract": CONTRACT}
    if step is not None:
        about["step"] = int(step)
    frameworks = {}
    for name in _FRAMEWORKS:
        version = getattr(sys.modules.get(name), "__version__", None)
        if version:
            frameworks[name] = str(version)
    if frameworks:
        about["frameworks"] = frameworks
    torch: Any = sys.modules.get("torch")
    if torch is not None and torch.cuda.is_available() and torch.cuda.is_initialized():
        used = max(torch.cuda.max_memory_reserved(i) for i in range(torch.cuda.device_count()))
        about["memory_used_mb"] = math.ceil(used / (1024 * 1024))
        if torch.version.cuda:
            about["cuda"] = str(torch.version.cuda)
    return about
