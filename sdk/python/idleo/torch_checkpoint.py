"""Checkpoints of a PyTorch training run: the model, the optimizer, the scheduler, the gradient scaler, the random
states (Python, NumPy, PyTorch on the CPU and on CUDA) and the place in the data. Needs PyTorch, which the IdleO job
image has.

    from idleo import checkpoint, torch_checkpoint

    data = torch_checkpoint.Sampler(len(dataset), seed=1)
    loader = DataLoader(dataset, batch_size=32, sampler=data)
    step = torch_checkpoint.restore(model, optimizer, scheduler, data=data)      # 0 on a first run
    while data.epoch < EPOCHS:
        for batch in loader:
            train(batch)
            step += 1
            data.advance(len(batch))
            if checkpoint.every(5):
                torch_checkpoint.save(model, optimizer, scheduler, data=data, step=step)
            if checkpoint.should_stop():
                raise SystemExit(0)
        data.next_epoch()

For one process on one GPU.
"""

from __future__ import annotations

import importlib
import random
import sys
from collections.abc import Iterator
from pathlib import Path
from typing import Any

from idleo import checkpoint

__all__ = ["Sampler", "random_states", "restore", "save", "set_random_states"]

_STATE = "state.pt"


class Sampler:
    """The order a dataset is read in, epoch by epoch, which a checkpoint remembers. Give it to
    `DataLoader(sampler=...)` and call `advance` with the size of each batch you've trained on, so that batches the
    loader has only read ahead are read again after a restart."""

    def __init__(self, size: int, seed: int = 0, shuffle: bool = True) -> None:
        self.size = size
        self.seed = seed
        self.shuffle = shuffle
        self.epoch = 0
        self.position = 0

    def __iter__(self) -> Iterator[int]:
        order: list[int]
        if self.shuffle:
            torch = _torch()
            of_this_epoch = torch.Generator().manual_seed(self.seed + self.epoch)
            order = torch.randperm(self.size, generator=of_this_epoch).tolist()
        else:
            order = list(range(self.size))
        return iter(order[self.position :])

    def __len__(self) -> int:
        """A whole epoch's size, part-read or not: frameworks count an epoch's batches with it."""
        return self.size

    def advance(self, count: int) -> None:
        self.position = min(self.size, self.position + count)

    def next_epoch(self) -> None:
        self.epoch += 1
        self.position = 0

    def state_dict(self) -> dict[str, int]:
        return {"size": self.size, "seed": self.seed, "epoch": self.epoch, "position": self.position}

    def load_state_dict(self, state: dict[str, int]) -> None:
        if state["size"] != self.size:
            raise ValueError(f"the checkpoint was saved over {state['size']} items, and there are {self.size} now")
        self.seed, self.epoch, self.position = state["seed"], state["epoch"], state["position"]


def save(
    model: Any,
    optimizer: Any = None,
    scheduler: Any = None,
    scaler: Any = None,
    *,
    data: Any = None,
    step: int = 0,
    extra: Any = None,
) -> Path:
    """Saves a checkpoint of the run. `data` is anything with a `state_dict`, such as a `Sampler`; `extra` is yours, of
    numbers, text, lists, dicts and tensors. Returns the checkpoint's folder."""
    torch = _torch()
    state: dict[str, Any] = {"model": model.state_dict(), "step": step, "random": random_states()}
    for name, part in _parts(optimizer, scheduler, scaler, data):
        state[name] = part.state_dict()
    if extra is not None:
        state["extra"] = extra
    return checkpoint._build(lambda folder: torch.save(state, folder / _STATE), step)


def restore(
    model: Any,
    optimizer: Any = None,
    scheduler: Any = None,
    scaler: Any = None,
    *,
    data: Any = None,
    extra: dict[str, Any] | None = None,
) -> int:
    """Puts the run back as the latest checkpoint had it, and returns its step: 0, changing nothing, when there's
    none. Build the model, the optimizer and the rest first, as on a first run. What was saved as `extra` is put into
    `extra`."""
    folder = checkpoint.latest()
    if folder is None or not (folder / _STATE).is_file():
        return 0
    torch = _torch()
    # Weights only: a checkpoint is data, and loading one never runs anything in it.
    state = torch.load(folder / _STATE, map_location="cpu", weights_only=True)
    model.load_state_dict(state["model"])
    for name, part in _parts(optimizer, scheduler, scaler, data):
        if name in state:
            part.load_state_dict(state[name])
    set_random_states(state["random"])
    if extra is not None and "extra" in state:
        extra.update(state["extra"])
    return int(state["step"])


def _torch() -> Any:
    try:
        return importlib.import_module("torch")
    except ModuleNotFoundError as missing:
        raise ModuleNotFoundError("idleo.torch_checkpoint needs PyTorch: pip install torch") from missing


def _parts(optimizer: Any, scheduler: Any, scaler: Any, data: Any) -> list[tuple[str, Any]]:
    named = (("optimizer", optimizer), ("scheduler", scheduler), ("scaler", scaler), ("data", data))
    return [(name, part) for name, part in named if part is not None]


def random_states() -> dict[str, Any]:
    """Every random state a training run draws from, as data that loads weights-only. For a framework that writes its
    own checkpoint and doesn't keep them."""
    torch = _torch()
    states: dict[str, Any] = {"python": random.getstate(), "torch": torch.get_rng_state()}
    numpy: Any = sys.modules.get("numpy")
    if numpy is not None:
        # As plain numbers, which loading weights only allows.
        name, keys, position, has_gauss, gauss = numpy.random.get_state()
        states["numpy"] = (str(name), keys.tolist(), int(position), int(has_gauss), float(gauss))
    if torch.cuda.is_available() and torch.cuda.is_initialized():
        states["cuda"] = torch.cuda.get_rng_state_all()
    return states


def set_random_states(states: dict[str, Any]) -> None:
    """Puts back what `random_states` returned."""
    torch = _torch()
    random.setstate(states["python"])
    torch.set_rng_state(states["torch"])
    if "numpy" in states:
        numpy: Any = importlib.import_module("numpy")
        name, keys, position, has_gauss, gauss = states["numpy"]
        numpy.random.set_state((name, numpy.array(keys, dtype=numpy.uint32), position, has_gauss, gauss))
    if "cuda" in states and torch.cuda.is_available():
        torch.cuda.set_rng_state_all(states["cuda"][: torch.cuda.device_count()])
