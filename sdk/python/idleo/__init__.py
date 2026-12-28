"""IdleO's Python SDK: run, follow and download sessions from a script or a notebook.

    from idleo import Client
    client = Client()
    s = client.sessions.run("fine-tune-simulated", inputs={"model": "./my-model", "data": "./train.jsonl"},
                            presets={"thoroughness": "standard"}, max_spend_paise=200_00)
    for line in s.logs(follow=True):
        print(line)
    s.wait()
    s.outputs.download("./out")

Inside a job, `from idleo import checkpoint` saves its progress; it needs nothing else installed.

The exceptions are in `idleo.errors`; `idleo.InsufficientCredit` and the rest work too.
"""

import importlib
from typing import TYPE_CHECKING, Any

if TYPE_CHECKING:
    from idleo import errors
    from idleo.client import Client
    from idleo.errors import IdleoError
    from idleo.images import Image, ImageNotChecked
    from idleo.money import format_money, minor_units, paise, rupees
    from idleo.session import Session

__all__ = [
    "Client",
    "IdleoError",
    "Image",
    "ImageNotChecked",
    "Session",
    "errors",
    "format_money",
    "minor_units",
    "paise",
    "rupees",
]

# Where each name lives. Imported when first asked for, so that the checkpoint helpers, which a job runs, need none of
# the client's dependencies.
_HOME = {
    "Client": "client",
    "IdleoError": "errors",
    "Image": "images",
    "ImageNotChecked": "images",
    "Session": "session",
    "format_money": "money",
    "minor_units": "money",
    "paise": "money",
    "rupees": "money",
}


def __getattr__(name: str) -> Any:
    """The client's names, and the exception classes, are reachable from the top: `idleo.NoGpuFree`."""
    if name == "errors":
        return importlib.import_module("idleo.errors")
    home = _HOME.get(name, "errors")
    try:
        return getattr(importlib.import_module(f"idleo.{home}"), name)
    except (AttributeError, ModuleNotFoundError):
        raise AttributeError(f"module 'idleo' has no attribute {name!r}") from None
