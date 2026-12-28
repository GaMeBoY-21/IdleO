"""Runs the checkpoint examples (sdk/python/examples/) for real, in the job image, interrupted and carried on, and holds
their losses to a run that was never interrupted (ADR 0095). Standard library only; needs Docker.

Each "laptop" is a new container on a new, empty folder. "Storage" is a folder written by the runner's rules
(agent/runner/src/uploads.rs): a checkpoint goes up once its `_DONE` is there, file by file, its `_COMPLETE` manifest
last; the next laptop brings down only a checkpoint with a manifest, checking every file's SHA-256. A laptop is lost with
SIGKILL, at a random step, and what it hadn't uploaded is lost with it.

    python3 resume.py --image idleo-pytorch:dev --platform linux/arm64 --work DIR --examples sdk/python/examples
"""

import argparse
import hashlib
import json
import os
import random
import re
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

STEPS = 240  # each example's run: 640 items, 16 a step, 6 times over
NOISE = 1e-6
LINE = re.compile(r"^step (\d+) loss ([0-9.]+)")


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def upload(laptop: Path, storage: Path, done: set[int]) -> None:
    """One sweep, as the runner makes it."""
    folder = laptop / "checkpoints"
    if not folder.is_dir():
        return
    for found in sorted((p for p in folder.iterdir() if p.name.isdigit()), key=lambda p: int(p.name)):
        number = int(found.name)
        if number in done or not (found / "_DONE").is_file():
            continue
        target = storage / f"{number:08}"
        files = []
        for source in sorted(p for p in found.rglob("*") if p.is_file() and p.name != "_DONE"):
            relative = source.relative_to(found).as_posix()
            (target / relative).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target / relative)
            files.append({"path": relative, "size": source.stat().st_size, "sha256": sha256(source)})
        (target / "_COMPLETE").write_text(json.dumps({"files": files}))
        done.add(number)


def newest(storage: Path) -> Path | None:
    """The newest complete checkpoint of any attempt: the latest attempt that has one, and its highest number."""
    complete = sorted(storage.glob("attempt-*/*/_COMPLETE"), key=lambda p: (int(p.parts[-3][8:]), p.parts[-2]))
    return complete[-1].parent if complete else None


def download(checkpoint: Path, into: Path) -> None:
    for file in json.loads((checkpoint / "_COMPLETE").read_text())["files"]:
        (into / file["path"]).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(checkpoint / file["path"], into / file["path"])
        if sha256(into / file["path"]) != file["sha256"]:
            raise SystemExit(f"{file['path']} of {checkpoint} doesn't match its manifest")


class Run:
    def __init__(self, options: argparse.Namespace, example: str, name: str) -> None:
        self.options = options
        self.example = example
        self.folder = options.work / name
        shutil.rmtree(self.folder, ignore_errors=True)
        (self.folder / "storage").mkdir(parents=True)
        self.losses: dict[int, float] = {}
        self.attempts = 0
        self.differences = 0.0

    def laptop(self, stop_after: int | None = None, signal: str = "KILL") -> list[str]:
        """One laptop: runs the example until it ends, or until it has made `stop_after` steps and is sent `signal`."""
        self.attempts += 1
        laptop = self.folder / f"laptop-{self.attempts}"
        (laptop / "resume").mkdir(parents=True)
        laptop.chmod(0o777)
        environment = {
            "SESSION_CHECKPOINT_DIR": "/work/checkpoints",
            "SESSION_CHECKPOINT_INTERVAL": "1",
            "STEP_SECONDS": "0.1",
            "OMP_NUM_THREADS": "1",
            "PYTHONPATH": "/extra",
        }
        start = newest(self.folder / "storage")
        if start is not None:
            download(start, laptop / "resume")
            environment["SESSION_RESUME_DIR"] = "/work/resume"
        name = f"idleo-resume-{os.getpid()}-{self.attempts}"
        command = ["docker", "run", "--rm", "--name", name, "--platform", self.options.platform, "--network", "none",
                   "--user", "10001:10001", "--read-only", "--tmpfs", "/tmp:size=1g", "--cap-drop", "ALL",
                   "--security-opt", "no-new-privileges", "-v", f"{laptop}:/work",
                   "-v", f"{self.options.examples}:/examples:ro", "-v", f"{self.options.work / 'extra'}:/extra:ro"]
        for key, value in environment.items():
            command += ["-e", f"{key}={value}"]
        command += [self.options.image, "python", f"/examples/{self.example}"]
        storage = self.folder / "storage" / f"attempt-{self.attempts}"
        uploaded: set[int] = set()
        finished = threading.Event()

        def sweep() -> None:
            while not finished.wait(0.3):
                try:
                    upload(laptop, storage, uploaded)
                except OSError:
                    pass  # the job removed an older one under us; the next sweep takes the newer

        sweeper = threading.Thread(target=sweep)
        sweeper.start()
        output, made, lost = [], 0, False
        process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        try:
            for line in process.stdout:
                output.append(line.rstrip())
                found = LINE.match(line)
                if not found:
                    continue
                step, loss = int(found[1]), float(found[2])
                if step in self.losses:
                    self.differences = max(self.differences, abs(self.losses[step] - loss))
                self.losses[step] = loss
                made += 1
                if stop_after is not None and made == stop_after:
                    lost = signal == "KILL"
                    if lost:
                        finished.set()
                        sweeper.join()  # nothing more leaves a laptop that's gone
                    subprocess.run(["docker", "kill", "--signal", signal, name], capture_output=True, check=False)
            code = process.wait(timeout=600)
        finally:
            subprocess.run(["docker", "rm", "-f", name], capture_output=True, check=False)
            finished.set()
            sweeper.join()
        if not lost:
            upload(laptop, storage, uploaded)  # the runner's last sweep, once the job has exited
            if code != 0:
                raise SystemExit(f"{self.example} exited {code}:\n" + "\n".join(output[-20:]))
        return output


def compare(name: str, run: Run, whole: Run) -> str:
    missing = [step for step in range(1, STEPS + 1) if step not in run.losses]
    if missing or len(whole.losses) != STEPS:
        raise SystemExit(f"{name}: steps missing: {missing[:5]} ({len(run.losses)} and {len(whole.losses)} of {STEPS})")
    apart = max(run.differences, max(abs(run.losses[s] - whole.losses[s]) for s in whole.losses))
    if apart > NOISE:
        first = next(s for s in sorted(whole.losses) if abs(run.losses[s] - whole.losses[s]) > NOISE)
        raise SystemExit(f"{name}: losses differ by up to {apart} from step {first} on")
    return f"{name}: {STEPS} steps on {run.attempts} laptops, largest difference in any loss {apart:g}"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--image", required=True)
    parser.add_argument("--platform", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--examples", type=Path, required=True)
    parser.add_argument("--kills", type=int, default=10)
    parser.add_argument("--seed", type=int, default=random.randrange(1_000_000))
    options = parser.parse_args()
    options.work, options.examples = options.work.resolve(), options.examples.resolve()
    here = Path(__file__).resolve().parent
    random.seed(options.seed)
    print(f"resume: seed {options.seed}", flush=True)
    # What the Lightning example needs beyond the image, for this check only: the four wheels of examples.lock.
    extra = options.work / "extra"
    shutil.rmtree(extra, ignore_errors=True)
    extra.mkdir(parents=True)
    extra.chmod(0o777)
    subprocess.run(
        ["docker", "run", "--rm", "--platform", options.platform, "--user", "10001:10001", "--cap-drop", "ALL",
         "-v", f"{extra}:/extra", "-v", f"{here}:/tests:ro", options.image, "python", "-m", "pip", "install",
         "--quiet", "--no-cache-dir", "--no-deps", "--require-hashes", "--only-binary=:all:", "--target", "/extra",
         "-r", "/tests/examples.lock"],
        check=True,
    )
    started = time.monotonic()
    wholes = {}
    for example in ("checkpoint_pytorch.py", "checkpoint_trainer.py", "checkpoint_lightning.py"):
        name = example.removesuffix(".py").removeprefix("checkpoint_")
        wholes[name] = whole = Run(options, example, f"{name}-whole")
        whole.laptop()
        # Asked to stop part-way (it saves and leaves), then lost without warning, then left to finish.
        run = Run(options, example, f"{name}-interrupted")
        said = run.laptop(stop_after=random.randint(20, 60), signal="TERM")
        if "stopped after saving" not in said:
            raise SystemExit(f"{name}: SIGTERM didn't end in a save:\n" + "\n".join(said[-20:]))
        resumed = run.laptop(stop_after=random.randint(30, 60))
        finished = run.laptop()
        for later in (resumed, finished):
            if not any(line.startswith("carrying on from") for line in later):
                raise SystemExit(f"{name}: a laptop didn't carry on:\n" + "\n".join(later[:10]))
        print("resume: " + compare(name, run, whole), flush=True)
    run = Run(options, "checkpoint_pytorch.py", "ten-kills")
    points = []
    for _ in range(options.kills):
        points.append(random.randint(1, 35))
        run.laptop(stop_after=points[-1])
    run.laptop()
    print(f"resume: {options.kills} laptops lost, after {', '.join(map(str, points))} steps of their own", flush=True)
    print("resume: " + compare("ten kills", run, wholes["pytorch"]), flush=True)
    print(f"resume: PASS in {time.monotonic() - started:.0f} s", flush=True)


if __name__ == "__main__":
    sys.exit(main())
