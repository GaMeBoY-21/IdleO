"""The client: who you are, your credit, the services, and your sessions."""

from __future__ import annotations

import builtins
import itertools
import time
import uuid
import warnings
from collections.abc import Callable, Iterable, Iterator, Mapping
from dataclasses import dataclass
from datetime import timedelta
from pathlib import Path
from types import TracebackType
from typing import Any
from urllib.parse import quote

import httpx

from idleo import _run_args as args
from idleo._config import api_url as resolve_api_url
from idleo._config import config_dir as resolve_config_dir
from idleo._generated.errors import RateLimited
from idleo._generated.gpu_classes import MB_PER_GB
from idleo._generated.models import (
    Availability,
    CreateSessionRequest,
    GpuListing,
    GpuPage,
    HistoryEntry,
    HistoryPage,
    IfLost,
    Internet,
    MeResponse,
    MonthUsage,
    QuoteResponse,
    SecretUse,
    SessionList,
    SessionResponse,
    TemplateList,
    TemplateResponse,
    UploadDetail,
    UploadList,
    UploadResponse,
    UsernameAvailability,
    WalletResponse,
)
from idleo._http import Transport
from idleo._keys import stored_key
from idleo._notebook import Status
from idleo._problem import IdleoError, NetworkError, ServerError, UsageError
from idleo._resume import PendingKeys, ResumeStore
from idleo._upload import Uploaded, Uploader
from idleo.images import Image, Images
from idleo.messages import Messages
from idleo.notifications import Notifications
from idleo.reports import Reports
from idleo.session import Session

#: An image to run: one of yours, or its id.
ImageArg = Image | str | uuid.UUID

#: A GPU to rent: one from `client.gpus()`, or its id.
GpuArg = GpuListing | str | uuid.UUID

#: How many times a booking is tried when the answer doesn't come, always with the same key.
BOOKING_TRIES = 3
#: The longest Retry-After a booking waits for by itself; a longer one is a real limit, for the person to read.
SOON_SECONDS = 5
PAGE = 100
LEDGER_PAGE = 50


class Templates:
    """The services you can run, from `GET /v1/templates`: the one list the web form and the command line's flags are
    made from."""

    def __init__(self, transport: Transport) -> None:
        self._transport = transport

    def list(self) -> builtins.list[TemplateResponse]:
        """Every template you can book, with its inputs, parameters and questions."""
        return self._transport.get("/v1/templates", TemplateList).templates

    def get(self, template_id: str) -> TemplateResponse:
        """One template by its id. Raises UsageError, naming the ones there are, for an id there isn't."""
        templates = self.list()
        for template in templates:
            if template.id == template_id:
                return template
        names = ", ".join(template.id for template in templates)
        raise UsageError(f"there's no template {template_id!r}; the templates are: {names}")


class Uploads:
    """Files and folders on their way to storage; the same upload the command line and the web app make."""

    def __init__(self, transport: Transport, resume: ResumeStore) -> None:
        self._transport = transport
        self._resume = resume

    def upload(self, path: str | Path, *, label: str | None = None, progress: bool | None = None) -> uuid.UUID:
        """Uploads a folder (every file, paths kept) or one file, straight to storage, and returns the upload's id,
        for `inputs=`. Called again with the same files after a failure, it carries on from the last part storage
        took."""
        root = Path(path).expanduser()
        name = label or root.name or "files"
        return uuid.UUID(self._upload(root, name, progress, keep_record=False).id)

    def _upload(self, root: Path, name: str, progress: bool | None, *, keep_record: bool) -> Uploaded:
        status = Status(progress)

        def show(label: str, sent: int, total: int) -> None:
            status.update(f"{label}: {sent * 100 // total if total else 100}%  {sent:,} of {total:,} bytes")

        return Uploader(self._transport, self._resume, on_progress=show).upload(root, name, keep_record=keep_record)

    def get(self, upload_id: str | uuid.UUID) -> UploadDetail:
        """One of your uploads, and every file in it."""
        return self._transport.get(f"/v1/uploads/{upload_id}", UploadDetail)

    def iter(self) -> Iterator[UploadResponse]:
        """Your uploads, newest first, a page at a time as you read them. Any that's `ready` can be a session's input
        again, by its id."""
        for page in self._transport.pages("/v1/uploads", UploadList, PAGE):
            yield from page.uploads

    def list(self, limit: int = 20) -> builtins.list[UploadResponse]:
        """Your newest uploads, up to `limit`."""
        return builtins.list(itertools.islice(self.iter(), limit))

    def delete(self, upload_id: str | uuid.UUID) -> None:
        """Deletes an upload. Sessions that already used it keep their outputs."""
        self._transport.call("DELETE", f"/v1/uploads/{upload_id}")

    def forget(self, uploaded: Uploaded) -> None:
        """Lets go of a kept upload record, once the booking that used it has been answered."""
        self._resume.forget(uploaded.fingerprint)


class Sessions:
    """Booking, finding and following sessions."""

    def __init__(self, transport: Transport, config: Path, templates: Templates, uploads: Uploads) -> None:
        self._transport = transport
        self._pending = PendingKeys(config)
        self._templates = templates
        self._uploads = uploads

    def run(
        self,
        template: str,
        *,
        inputs: Mapping[str, args.InputValue] | None = None,
        params: Mapping[str, Any] | None = None,
        presets: Mapping[str, str] | None = None,
        gpu_memory_gb: int | None = None,
        max_spend_paise: int | None = None,
        max_runtime: int | timedelta | None = None,
        progress: bool | None = None,
        max_spend: int | None = None,
        image: ImageArg | None = None,
        internet: Mapping[str, Any] | None = None,
        gpu: GpuArg | None = None,
        gpu_price_per_hour: int | None = None,
        if_lost: str | None = None,
        restartable: bool | None = None,
        secrets: Iterable[str] | Mapping[str, str] | None = None,
    ) -> Session:
        """Uploads the inputs and books the session; it doesn't wait for it (use `wait()` and `logs()`).

        `inputs` maps each of the template's input names to a folder or file on this computer (uploaded first, paths
        kept, carried on if a first try was cut off), an https:// link the job fetches itself, or the id of an upload
        you made before. `max_spend_paise` is the most the session may cost, in paise (`200_00` is ₹200); the
        template's usual budget if left out. `max_runtime` is seconds or a timedelta. `progress` shows the upload as it
        goes: by default only in a notebook. `max_spend` is the old name of `max_spend_paise`, kept for one release.
        `image` is your own image, or its id, for the `custom-image` template: checked and ready (`client.images`).
        `internet` is what the job reaches: left out, the package and model sites (PyPI, Hugging Face, GitHub, PyTorch,
        NVIDIA, conda) and your links' sites; `{"sites": ["data.example.org", "*.example.org"]}` adds up to 10 more;
        `{"mode": "none"}` leaves only your links' sites.
        `gpu` is the GPU to rent, from `client.gpus()`: that laptop at that price, or GpuGone or GpuPriceChanged is
        raised; never another in its place. By its id alone, give the price you saw too, as `gpu_price_per_hour`, in
        paise. Left out, we pick the best one free. `if_lost` is what happens if the laptop goes offline: `"move"`,
        the default, carries the job on from its last checkpoint (see `idleo.checkpoint`) on a similar one at the same
        price or less; `"stop"` ends there and keeps what was saved, for a job that must never run twice.
        `restartable=True` says the job does no harm run twice: if the laptop goes offline before it saved a checkpoint,
        it starts again from the beginning on another, instead of ending.
        `secrets` names the saved secrets the job gets (save them in the web app: Account, Secrets), each as the file
        `/run/secrets/<name>`: `["HF_TOKEN"]`; `{"HF_TOKEN": "variable"}` also sets the variable of that name. The
        laptop's owner could read them while the job runs, so use a token that can only read, and revoke it afterwards.
        """
        budget = _budget(max_spend_paise, max_spend)
        picked = _Picked.of(gpu, gpu_price_per_hour, if_lost)

        kept: builtins.list[Uploaded] = []

        def upload(name: str, path: Path) -> uuid.UUID:
            done = self._uploads._upload(path.expanduser(), name, progress, keep_record=True)
            kept.append(done)
            return uuid.UUID(done.id)

        found = self._templates.get(template)
        request, asked = self._request(
            found, inputs, params, presets, gpu_memory_gb, budget, max_runtime, upload, image, internet, picked, secrets
        )
        asked += _restartable(request, restartable, if_lost)
        return self._book(request, asked, kept)

    def create(
        self,
        template: str,
        *,
        inputs: Mapping[str, args.InputValue] | None = None,
        params: Mapping[str, Any] | None = None,
        presets: Mapping[str, str] | None = None,
        gpu_memory_gb: int | None = None,
        max_spend_paise: int | None = None,
        max_runtime: int | timedelta | None = None,
        max_spend: int | None = None,
        image: ImageArg | None = None,
        internet: Mapping[str, Any] | None = None,
        gpu: GpuArg | None = None,
        gpu_price_per_hour: int | None = None,
        if_lost: str | None = None,
        restartable: bool | None = None,
        secrets: Iterable[str] | Mapping[str, str] | None = None,
    ) -> Session:
        """Books a session without uploading anything: each input is an https:// link or the id of an upload made
        with `client.uploads.upload()`. It doesn't follow the session either. The arguments are `run()`'s."""
        budget = _budget(max_spend_paise, max_spend)
        picked = _Picked.of(gpu, gpu_price_per_hour, if_lost)

        def refuse(name: str, path: Path) -> uuid.UUID:
            raise UsageError(f"{name} is a path on this computer; use sessions.run() to upload it, or uploads.upload()")

        found = self._templates.get(template)
        request, asked = self._request(
            found, inputs, params, presets, gpu_memory_gb, budget, max_runtime, refuse, image, internet, picked, secrets
        )
        asked += _restartable(request, restartable, if_lost)
        return self._book(request, asked, [])

    def quote(
        self,
        template: str,
        *,
        inputs: Mapping[str, args.InputValue] | None = None,
        params: Mapping[str, Any] | None = None,
        presets: Mapping[str, str] | None = None,
        gpu_memory_gb: int | None = None,
        max_spend_paise: int | None = None,
        max_runtime: int | timedelta | None = None,
        progress: bool | None = None,
        image: ImageArg | None = None,
        internet: Mapping[str, Any] | None = None,
        gpu: GpuArg | None = None,
        gpu_price_per_hour: int | None = None,
        if_lost: str | None = None,
        restartable: bool | None = None,
        secrets: Iterable[str] | Mapping[str, str] | None = None,
    ) -> QuoteResponse:
        """What booking exactly this would set aside to start (`hold_paise`; the most it can cost is your
        `max_spend_paise`), how many GPUs fit it now and at what price, and whether your credit covers the hold.

        It's the same check as booking, and reserves nothing. Files on this computer are uploaded first, since the check
        reads them; `run()` with the same files then uses that upload. The arguments are `run()`'s."""
        picked = _Picked.of(gpu, gpu_price_per_hour, if_lost)

        def upload(name: str, path: Path) -> uuid.UUID:
            return uuid.UUID(self._uploads._upload(path.expanduser(), name, progress, keep_record=True).id)

        found = self._templates.get(template)
        request, _ = self._request(
            found,
            inputs,
            params,
            presets,
            gpu_memory_gb,
            max_spend_paise,
            max_runtime,
            upload,
            image,
            internet,
            picked,
            secrets,
        )
        _restartable(request, restartable, if_lost)
        return self._transport.post("/v1/session-quotes", QuoteResponse, request)

    def get(self, session_id: str | uuid.UUID) -> Session:
        """One of your sessions by its id."""
        return Session(self._transport, self._transport.get(f"/v1/sessions/{session_id}", SessionResponse))

    def iter(self, *, active: bool | None = None) -> Iterator[Session]:
        """Your sessions, newest first, a page at a time as you read them. `active` keeps only those still going."""
        params: dict[str, str | int | bool] = {} if active is None else {"active": active}
        for page in self._transport.pages("/v1/sessions", SessionList, PAGE, params):
            for data in page.sessions:
                yield Session(self._transport, data)

    def list(self, *, active: bool | None = None, limit: int = 20) -> builtins.list[Session]:
        """Your newest sessions, up to `limit`."""
        return builtins.list(itertools.islice(self.iter(active=active), limit))

    def _request(
        self,
        template: TemplateResponse,
        inputs: Mapping[str, args.InputValue] | None,
        params: Mapping[str, Any] | None,
        presets: Mapping[str, str] | None,
        gpu_memory_gb: int | None,
        max_spend_paise: int | None,
        max_runtime: int | timedelta | None,
        upload: Callable[[str, Path], uuid.UUID],
        image: ImageArg | None = None,
        internet: Mapping[str, Any] | None = None,
        picked: _Picked | None = None,
        secrets: Iterable[str] | Mapping[str, str] | None = None,
    ) -> tuple[CreateSessionRequest, str]:
        """Everything is checked against the template first; only then is anything uploaded, in the order the
        template names its inputs. Returns the request and what was asked for (`_run_args.asked_for`)."""
        given = args.map_inputs(inputs, template)
        typed = args.map_params(params, template)
        answers = args.map_presets(presets, template)
        spend = args.spend(max_spend_paise, template)
        runtime = args.runtime_seconds(max_runtime)
        vram = args.vram_mb(gpu_memory_gb, template)
        request = CreateSessionRequest(
            template_id=template.id,
            params=typed,
            presets=answers,
            max_spend_paise=spend,
            max_runtime_seconds=runtime,
            vram_needed_mb=vram,
        )
        booked: dict[str, Any] = {}
        for name in (input_.name for input_ in template.inputs):
            value = given.get(name)
            if isinstance(value, args.Link):
                booked[name] = {"url": value.url}
            elif isinstance(value, args.Existing):
                booked[name] = {"uploadId": str(value.upload_id)}
            elif isinstance(value, args.Upload):
                booked[name] = {"uploadId": str(upload(name, value.path))}
        request.inputs = booked
        asked = args.asked_for(template.id, given, typed, answers, spend, runtime, vram)
        image_id = _image_id(template, image)
        if image_id is not None:
            request.image_id = image_id
            # The renter's own image is part of what was asked for; without one the key is as it always was.
            asked += f"|image={image_id}"
        if internet is not None:
            request.internet = Internet.model_validate(dict(internet))
            # What the job reaches is part of what was asked for, when it's said.
            asked += "|internet=" + request.internet.model_dump_json(exclude_none=True)
        if picked is not None:
            request.gpu = picked.gpu
            request.gpu_price_per_hour = picked.price_per_hour
            request.if_lost = picked.if_lost
            # Another laptop, or another price for it, is another booking.
            asked += f"|gpu={picked.gpu}@{picked.price_per_hour}|if_lost={picked.if_lost}"
        if secrets:
            request.secrets = _secrets(secrets)
            asked += "".join(f"|secret={use.name}:{bool(use.variable)}" for use in request.secrets)
        return request, asked

    def _book(self, request: CreateSessionRequest, asked: str, kept: builtins.list[Uploaded]) -> Session:
        """`POST /v1/sessions`, keeping its Idempotency-Key, from what was `asked` for, until the API answers, and
        trying again with the same key when no answer comes, or when another of the person's bookings was being made
        just then. Once answered, the kept upload records go too."""
        key = self._pending.key_for(asked)

        def answered() -> None:
            self._pending.answered(asked)
            for done in kept:
                self._uploads.forget(done)

        tries = 0
        while True:
            tries += 1
            try:
                data = self._transport.post("/v1/sessions", SessionResponse, request, key)
            except (NetworkError, ServerError) as error:
                if tries >= BOOKING_TRIES:
                    raise type(error)(
                        f"{error}\nThe booking may or may not have gone through. Run the same call again: it won't "
                        "book twice."
                    ) from error
                self._transport.sleep(tries * 2)
            except RateLimited as error:
                # Another of the person's bookings was being made just then: wait as asked, and send it again.
                wait = error.retry_after
                if wait is None or wait > SOON_SECONDS or tries >= BOOKING_TRIES:
                    answered()
                    raise
                self._transport.sleep(wait)
            except IdleoError:
                # The API's answer is final: the key has done its job.
                answered()
                raise
            else:
                answered()
                return Session(self._transport, data)


@dataclass(frozen=True)
class _Picked:
    """The GPU to rent, at the price the renter saw, and what happens if its laptop is lost (ADR 0087)."""

    gpu: uuid.UUID | None
    price_per_hour: int | None
    if_lost: IfLost | None

    @staticmethod
    def of(gpu: GpuArg | None, price_per_hour: int | None, if_lost: str | None) -> _Picked | None:
        if if_lost not in (None, "move", "stop"):
            raise UsageError(f"if_lost is 'move' or 'stop', not {if_lost!r}")
        lost = None if if_lost is None else IfLost(if_lost)
        if gpu is None:
            if price_per_hour is not None:
                raise UsageError("gpu_price_per_hour is the price of the GPU you picked: name it in gpu=")
            return None if lost is None else _Picked(None, None, lost)
        if isinstance(gpu, GpuListing):
            return _Picked(gpu.id, gpu.price_per_hour if price_per_hour is None else price_per_hour, lost)
        if price_per_hour is None:
            raise UsageError("give the price you saw too, as gpu_price_per_hour, or pass the GPU from client.gpus()")
        try:
            return _Picked(gpu if isinstance(gpu, uuid.UUID) else uuid.UUID(str(gpu)), price_per_hour, lost)
        except ValueError:
            raise UsageError(f"{gpu!r} isn't a GPU's id; see client.gpus()") from None


def _restartable(request: CreateSessionRequest, restartable: bool | None, if_lost: str | None) -> str:
    """Puts `restartable` on the request when it's said, and returns what it adds to what was asked for."""
    if restartable is None:
        return ""
    if restartable and if_lost == "stop":
        raise UsageError("restartable=True starts the job again and if_lost='stop' never does: say one")
    request.restartable = restartable
    return f"|restartable={restartable}"


def _secrets(secrets: Iterable[str] | Mapping[str, str]) -> builtins.list[SecretUse]:
    """The saved secrets a job gets, by name (ADR 0088): a file each, and a variable for the ones that say so."""
    if isinstance(secrets, str):
        raise UsageError(f"secrets takes a list of names, like [{secrets!r}]")
    how = dict(secrets) if isinstance(secrets, Mapping) else dict.fromkeys(secrets, "file")
    for name, given in how.items():
        if given not in ("file", "variable"):
            # Never the value back: it may be the secret itself, given by mistake.
            raise UsageError(
                f'secrets[{name!r}] must be "file" or "variable": the value is saved in the web app, never given here'
            )
    return [SecretUse(name=name, variable=given == "variable") for name, given in how.items()]


def _image_id(template: TemplateResponse, image: ImageArg | None) -> uuid.UUID | None:
    """The renter's own image for a template that runs one (ADR 0042); none for any other."""
    if not template.own_image:
        if image is not None:
            raise UsageError(f"{template.id} runs its own image; leave out image=")
        return None
    if image is None:
        raise UsageError(
            f"{template.id} runs your own image: check one with client.images.submit(...).wait(), then pass image="
        )
    if isinstance(image, Image):
        return image.id
    try:
        return image if isinstance(image, uuid.UUID) else uuid.UUID(str(image))
    except ValueError:
        raise UsageError(f"{image!r} isn't an image id; see client.images.list()") from None


def _budget(max_spend_paise: int | None, max_spend: int | None) -> int | None:
    """The budget, from its name or from its old one, which still works for one release with a warning."""
    if max_spend is None:
        return max_spend_paise
    warnings.warn(
        "max_spend is now max_spend_paise (the same paise); the old name goes in the next release",
        DeprecationWarning,
        stacklevel=3,
    )
    if max_spend_paise is not None and max_spend_paise != max_spend:
        raise UsageError("give max_spend_paise only; max_spend is its old name")
    return max_spend


class Client:
    """Your account's door to the API.

    The API key is `api_key`, else the `IDLEO_API_KEY` environment variable, else the one `idleo login` stored on this
    computer (the keychain, or the credentials file in the config folder). The API's address is `api_url`, else
    `IDLEO_API_URL`, else the local stack. Without a key every call raises NotSignedIn.
    """

    def __init__(
        self,
        api_key: str | None = None,
        api_url: str | None = None,
        *,
        config_dir: str | Path | None = None,
        transport: httpx.BaseTransport | None = None,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        base = resolve_api_url(api_url)
        directory = resolve_config_dir(config_dir)
        key = (api_key or "").strip() or stored_key(base, directory)
        self._transport = Transport(base, key, transport=transport, sleep=sleep)
        self.templates = Templates(self._transport)
        self.uploads = Uploads(self._transport, ResumeStore(directory))
        self.sessions = Sessions(self._transport, directory, self.templates, self.uploads)
        self.images = Images(self._transport)
        self.reports = Reports(self._transport)
        self.notifications = Notifications(self._transport)
        self.messages = Messages(self._transport)

    def me(self) -> MeResponse:
        """Who you're signed in as."""
        return self._transport.get("/v1/me", MeResponse)

    def username_available(self, name: str) -> UsernameAvailability:
        """Whether a username is free: `available`, `yours`, `taken` (with free names like it), `reserved` or `invalid`.

        Your own is `client.me().username`. Choosing or changing it takes a browser's sign-in, in the web app's Account.
        """
        return self._transport.get(f"/v1/usernames/{quote(name, safe='')}/availability", UsernameAvailability)

    def credit(self) -> WalletResponse:
        """Your balance, what's held for running sessions, and what's available; all in paise."""
        return self._transport.get("/v1/wallet", WalletResponse)

    def credit_history(self, limit: int = 20) -> builtins.list[HistoryEntry]:
        """The newest movements of your credit, up to `limit`: grants, top-ups, sessions and what was given back."""
        return builtins.list(itertools.islice(self._credit_entries(), limit))

    def _credit_entries(self) -> Iterator[HistoryEntry]:
        # The ledger's pages are at most 50 entries (the control plane's LedgerPages.MAX_PAGE).
        for page in self._transport.pages("/v1/wallet/transactions", HistoryPage, LEDGER_PAGE):
            yield from page.entries

    def usage(self) -> MonthUsage:
        """What you've run and spent this month, in all and day by day."""
        return self._transport.get("/v1/usage", MonthUsage)

    def availability(self) -> Availability:
        """Which GPU memory classes have a host online now, and their price."""
        return self._transport.get("/v1/availability", Availability)

    def gpus(
        self,
        *,
        free: bool = False,
        template: str | None = None,
        model: str | None = None,
        gpu_memory_gb: int | None = None,
        max_price_per_hour: int | None = None,
        sort: str = "best",
    ) -> builtins.list[GpuListing]:
        """The GPUs online now, one per laptop, to pick from: pass one to `sessions.run(gpu=...)`. A figure nobody has
        measured or reported is None.

        `free` keeps the ones free now, `template` the ones that can run it, `gpu_memory_gb` those with at least that
        much memory, `max_price_per_hour` (in paise) those at that price or less. `sort` is `best`, `price`, `fastest`,
        `value` (the most speed for the price), `memory` or `reliable`."""
        given: dict[str, str | int | bool | None] = {
            "free": free or None,
            "templateId": template,
            "model": model,
            "minGpuMemoryMb": None if gpu_memory_gb is None else gpu_memory_gb * MB_PER_GB,
            "maxPricePerHour": max_price_per_hour,
            "sort": sort,
            "limit": PAGE,
        }
        params = {name: value for name, value in given.items() if value is not None}
        found: builtins.list[GpuListing] = []
        offset: int | None = 0
        while offset is not None:
            page = self._transport.get("/v1/gpus", GpuPage, {**params, "offset": offset})
            found += page.gpus
            offset = page.next_offset
        return found

    def close(self) -> None:
        """Closes the connections; a `with Client() as client:` block does it for you."""
        self._transport.close()

    def __enter__(self) -> Client:
        return self

    def __exit__(
        self, exc_type: type[BaseException] | None, exc: BaseException | None, tb: TracebackType | None
    ) -> None:
        self.close()

    def __repr__(self) -> str:
        return f"Client(api_url={self._transport.base!r}, signed_in={bool(self._transport.key)})"
