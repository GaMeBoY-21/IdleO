IdleO's Python SDK: run, follow and download sessions from a script or a notebook. It works like the command line: the same sign-in, the same uploads that carry on after a failure, and the same meanings for what goes wrong.

## Install and sign in

From a copy of the repository: `pip install ./sdk/python` (or `uv add ./sdk/python`). It needs Python 3.10 or newer.

`Client()` finds your API key in this order: the `api_key` argument, the `IDLEO_API_KEY` environment variable, then the key `idleo login` stored on this computer. So after `idleo login` there is nothing to set. The API's address is the `api_url` argument, else `IDLEO_API_URL`.

## Run a session

```python
from idleo import Client

client = Client()
s = client.sessions.run(
    "fine-tune-simulated",
    inputs={"model": "./my-model", "data": "./train.jsonl"},
    presets={"thoroughness": "standard"},
    max_spend_paise=200_00,
)
for line in s.logs(follow=True):
    print(line)
s.wait()
s.outputs.download("./out")
```

You bring the model and the data; we provide the GPU. Each input is a folder or file on your computer (uploaded first, with its paths kept), the id of an upload you made before, or, where a service takes one, an https link. The names of a service's inputs, presets and parameters are in the services page, or `client.templates.list()`.

Money is whole minor units of your account's currency: `max_spend_paise=200_00` is ₹200 in India, and $200 for an account in dollars. `idleo.format_money(amount, currency)` writes an amount for people.

In a Jupyter notebook, `wait()`, `logs(follow=True)` and uploads show their progress as a line that updates in place; anywhere else they are silent unless you pass `progress=True`.

## `Client`

Your account's door to the API.

The API key is `api_key`, else the `IDLEO_API_KEY` environment variable, else the one `idleo login` stored on this
computer (the keychain, or the credentials file in the config folder). The API's address is `api_url`, else
`IDLEO_API_URL`, else the local stack. Without a key every call raises NotSignedIn.

### `client.me() -> MeResponse`

Who you're signed in as.

### `client.credit() -> WalletResponse`

Your balance, what's held for running sessions, and what's available; all in paise.

### `client.credit_history(limit: int = 20) -> list[HistoryEntry]`

The newest movements of your credit, up to `limit`: grants, top-ups, sessions and what was given back.

### `client.usage() -> MonthUsage`

What you've run and spent this month, in all and day by day.

### `client.gpus(*, free: bool = False, template: str | None = None, model: str | None = None, gpu_memory_gb: int | None = None, max_price_per_hour: int | None = None, sort: str = best) -> list[GpuListing]`

The GPUs online now, one per laptop, to pick from: pass one to `sessions.run(gpu=...)`. A figure nobody has
measured or reported is None.

`free` keeps the ones free now, `template` the ones that can run it, `gpu_memory_gb` those with at least that
much memory, `max_price_per_hour` (in paise) those at that price or less. `sort` is `best`, `price`, `fastest`,
`value` (the most speed for the price), `memory` or `reliable`.

### `client.availability() -> Availability`

Which GPU memory classes have a host online now, and their price.

### `client.close() -> None`

Closes the connections; a `with Client() as client:` block does it for you.

## `client.templates`

The services you can run, from `GET /v1/templates`: the one list the web form and the command line's flags are
made from.

### `client.templates.list() -> list[TemplateResponse]`

Every template you can book, with its inputs, parameters and questions.

### `client.templates.get(template_id: str) -> TemplateResponse`

One template by its id. Raises UsageError, naming the ones there are, for an id there isn't.

## `client.uploads`

Files and folders on their way to storage; the same upload the command line and the web app make.

### `client.uploads.upload(path: str | Path, *, label: str | None = None, progress: bool | None = None) -> uuid.UUID`

Uploads a folder (every file, paths kept) or one file, straight to storage, and returns the upload's id,
for `inputs=`. Called again with the same files after a failure, it carries on from the last part storage
took.

### `client.uploads.list(limit: int = 20) -> list[UploadResponse]`

Your newest uploads, up to `limit`.

### `client.uploads.iter() -> Iterator[UploadResponse]`

Your uploads, newest first, a page at a time as you read them. Any that's `ready` can be a session's input
again, by its id.

### `client.uploads.get(upload_id: str | uuid.UUID) -> UploadDetail`

One of your uploads, and every file in it.

### `client.uploads.delete(upload_id: str | uuid.UUID) -> None`

Deletes an upload. Sessions that already used it keep their outputs.

## `client.sessions`

Booking, finding and following sessions.

### `client.sessions.run(template: str, *, inputs: Mapping[str, str | Path | UUID] | None = None, params: Mapping[str, Any] | None = None, presets: Mapping[str, str] | None = None, gpu_memory_gb: int | None = None, max_spend_paise: int | None = None, max_runtime: int | timedelta | None = None, progress: bool | None = None, max_spend: int | None = None, image: ImageArg | None = None, internet: Mapping[str, Any] | None = None, gpu: GpuArg | None = None, gpu_price_per_hour: int | None = None, if_lost: str | None = None, restartable: bool | None = None, secrets: Iterable[str] | Mapping[str, str] | None = None) -> Session`

Uploads the inputs and books the session; it doesn't wait for it (use `wait()` and `logs()`).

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

### `client.sessions.quote(template: str, *, inputs: Mapping[str, str | Path | UUID] | None = None, params: Mapping[str, Any] | None = None, presets: Mapping[str, str] | None = None, gpu_memory_gb: int | None = None, max_spend_paise: int | None = None, max_runtime: int | timedelta | None = None, progress: bool | None = None, image: ImageArg | None = None, internet: Mapping[str, Any] | None = None, gpu: GpuArg | None = None, gpu_price_per_hour: int | None = None, if_lost: str | None = None, restartable: bool | None = None, secrets: Iterable[str] | Mapping[str, str] | None = None) -> QuoteResponse`

What booking exactly this would set aside to start (`hold_paise`; the most it can cost is your
`max_spend_paise`), how many GPUs fit it now and at what price, and whether your credit covers the hold.

It's the same check as booking, and reserves nothing. Files on this computer are uploaded first, since the check
reads them; `run()` with the same files then uses that upload. The arguments are `run()`'s.

### `client.sessions.create(template: str, *, inputs: Mapping[str, str | Path | UUID] | None = None, params: Mapping[str, Any] | None = None, presets: Mapping[str, str] | None = None, gpu_memory_gb: int | None = None, max_spend_paise: int | None = None, max_runtime: int | timedelta | None = None, max_spend: int | None = None, image: ImageArg | None = None, internet: Mapping[str, Any] | None = None, gpu: GpuArg | None = None, gpu_price_per_hour: int | None = None, if_lost: str | None = None, restartable: bool | None = None, secrets: Iterable[str] | Mapping[str, str] | None = None) -> Session`

Books a session without uploading anything: each input is an https:// link or the id of an upload made
with `client.uploads.upload()`. It doesn't follow the session either. The arguments are `run()`'s.

### `client.sessions.get(session_id: str | uuid.UUID) -> Session`

One of your sessions by its id.

### `client.sessions.list(*, active: bool | None = None, limit: int = 20) -> list[Session]`

Your newest sessions, up to `limit`.

### `client.sessions.iter(*, active: bool | None = None) -> Iterator[Session]`

Your sessions, newest first, a page at a time as you read them. `active` keeps only those still going.

## `Session`

A booked session. `data` is the API's whole answer as of the last refresh; `refresh()` asks again.

### `session.id`

The session's id.

### `session.state`

Where it is: `REQUESTED`, `RUNNING`, `COMPLETED`, `FAILED`, `CANCELLED`, `NO_HOST_FREE`, or between them.

### `session.settled`

True once nothing will change any more: the charge is final.

### `session.charged_paise`

What has been charged, in minor units of `currency`; final once `settled`.

### `session.cost_paise`

What it has cost so far: what's been charged, and what has run since but isn't settled yet.

### `session.max_spend_paise`

The most it may cost, in minor units of `currency`: the spending cap it was booked with.

### `session.error_code`

Why it ended badly, when it did (a code the API names); None otherwise.

### `session.gpu`

The GPU it runs on (model and memory), once one is assigned.

### `session.started_at`

When it began running (UTC), if it has.

### `session.ended_at`

When it stopped running (UTC), if it has.

### `session.refresh() -> Session`

Asks the API for the session as it is now, and returns it.

### `session.events() -> Iterator[Event]`

The live view: the whole session each time it changes, and a note when a new log chunk exists. A dropped
connection is picked up again; it ends once the session is settled.

### `session.wait(timeout: float | None = None, *, progress: bool | None = None, check: bool = True) -> Session`

Waits until the session is settled and returns it, with its final figures.

`progress` shows its state and cost as it goes: by default only in a notebook. With `check` (the default) a
session that didn't complete raises: NoGpuFree if no GPU became free for it, else SessionNotCompleted, which
carries the session. Raises WaitTimeout if `timeout` seconds pass first; the session keeps going.

### `session.logs(follow: bool = False, *, progress: bool | None = None) -> Iterator[str]`

The session's log, a line at a time, from the start. With `follow`, lines keep coming as they're written,
until the session is settled and its log complete (a notebook also shows its state, `progress`).

### `session.stop(checkpoint_first: bool = True) -> Session`

Stops a running session, giving the job about a minute to finish what it's doing unless told not to; you're
charged only for the minutes it ran. What's in its outputs folder is then saved, if there's time;
not when it's told not to wait.

### `session.cancel() -> Session`

Cancels a session that hasn't started; nothing is charged.

### `session.outputs`

What an ended session made: `outputs.list()` and `outputs.download(folder)`. One that failed or was stopped
has what there was time to save.

### `session.rate(stars: int, comment: str | None = None, tags: list[str] | None = None) -> SessionRating`

Rates the session from 1 to 5 stars once it has ended; only we read the comment. Rating again changes it,
until `rateable_until`. `tags` are quick tags: "fast", "stable", "started-quickly" or "as-described" with 4 or 5
stars; "slow", "disconnected", "slow-to-start" or "not-as-described" with 1 to 3. Left out, the tags it had that
still fit are kept.

### `session.rating() -> SessionRating`

The rating you gave it, if any, and whether you still can.

### `session.report(reason: str, details: str | None = None) -> DisputeResponse`

Reports a problem with the session, within 7 days of its end (`client.reports.create()` lists the reasons).
We look into it and may give credit back.

## `Outputs`

`session.outputs`: what an ended session made.

### `session.outputs.list() -> list[Output]`

The files, each with its size and a short-lived download link. Raises OutputsNotReady until it has ended.

### `session.outputs.download(directory: str | Path, *, on_progress: Callable[[str, int, int], None] | None = None) -> list[Path]`

Downloads every file into `directory`, keeping its path; a file already whole is left, a part-way one is
carried on. Returns where each went.

## `client.images`

Your own container images (`client.images`). Using one needs a verified PAN.

### `client.images.submit(reference: str, *, username: str | None = None, token: str | None = None) -> Image`

Queues a check of `reference` (a tag or a digest). A private registry needs `username` and a read-only
`token`, which is kept sealed, used only to download the image, and never shown back. Call `wait()` on the
result for the check.

### `client.images.get(image_id: str | uuid.UUID) -> Image`



### `client.images.list() -> list[Image]`

Your images, newest first.

### `client.images.can_use() -> tuple[bool, str | None]`

Whether you may use your own images now, and if not, what to do.

### `client.images.remove(image_id: str | uuid.UUID) -> None`

Removes an image, and its registry token unless another of your images uses it.

## `Image`

One of your images and its check. Its fields are the API's `ImageResponse` (`state`, `reason`, `detail`,
`progress`, `result`); `refresh()` reads it again.

### `image.id`



### `image.reference`



### `image.state`

`queued`, `checking`, `ready`, `blocked` or `failed` (not checked: check it again).

### `image.detail`

Why it's blocked or wasn't checked, in plain words.

### `image.warnings`

What the check found that doesn't block it: known vulnerabilities, secrets, a root USER, no shell.

### `image.done`

Whether its check has ended.

### `image.refresh() -> Image`



### `image.wait(timeout: float | None = None, *, progress: bool | None = None, check: bool = True) -> Image`

Waits until the check has ended and returns the image. With `check` (the default) an image that isn't ready
raises ImageNotChecked, which carries it. Raises WaitTimeout if `timeout` seconds pass first; the check goes on.
`progress` shows it as it goes: by default only in a notebook.

### `image.vulnerabilities() -> VulnerabilityList`

Everything Trivy found, most severe first (at most 5,000), with the counts by severity.

## `client.reports`

Your reports (`client.reports`). `session.report()` makes one.

### `client.reports.create(session_id: str | uuid.UUID, reason: str, details: str | None = None) -> DisputeResponse`

Reports a problem with a session within 7 days of its end. `reason` is one of `didnt_start`, `failed`,
`slow`, `host_stopped`, `wrong_output`, `charged_wrong` or `other`. A session is reported once.

### `client.reports.get(report_id: str | uuid.UUID) -> DisputeResponse`

One report: its state (`open`, `refunded` or `not_refunded`), our answer, and what was given back.

### `client.reports.list(limit: int = 20) -> list[DisputeResponse]`

Your newest reports, up to `limit`.

### `client.reports.iter() -> Iterator[DisputeResponse]`

Your reports, newest first, a page at a time as you read them.

## `client.notifications`

Your messages (`client.notifications`).

### `client.notifications.list(limit: int = 20) -> list[InboxItem]`

Your newest messages, up to `limit`.

### `client.notifications.iter() -> Iterator[InboxItem]`

Your messages, newest first, a page at a time as you read them.

### `client.notifications.mark_read(message: InboxItem | str | uuid.UUID, *, and_older: bool = False) -> int`

Marks a message as read, and with `and_older` every one before it too. Returns how many are left unread.

## Money

### `idleo.format_money(minor_units: int, currency: str = INR) -> str`

`₹1,23,456.78`, `$1,234.56` or `¥500` for whole minor units of a currency; a minus sign for a negative amount.

### `idleo.minor_units(text: str, currency: str = INR) -> int`

An amount a person types, exactly: in INR `500`, `12.5` and `₹1,200.05` are 50000, 1250 and 120005.

### `idleo.rupees(paise: int) -> str`

`₹1,23,456.78` for 12,345,678 paise: `format_money()` in INR.

### `idleo.paise(text: str) -> int`

Rupees a person types, to paise, exactly: `minor_units()` in INR.

## Exceptions

Everything the SDK raises on purpose is an `idleo.errors.IdleoError`, and each class says what the command line would exit with (`exit_code`). The API's problems have one class each, named from the problem type (`insufficient-credit` is `InsufficientCredit`); a 429 carries `retry_after`, and a 400 about invalid fields carries `fields`.

| Class | Problem type | HTTP | Exit code |
| --- | --- | --- | --- |
| `ValidationFailed` | `validation-failed` | 400 | 2 |
| `MalformedRequest` | `malformed-request` | 400 | 2 |
| `Unauthenticated` | `unauthenticated` | 401 | 5 |
| `AccountSuspended` | `account-suspended` | 403 | 1 |
| `EmailNotVerified` | `email-not-verified` | 403 | 1 |
| `InviteRequired` | `invite-required` | 403 | 5 |
| `InviteInvalid` | `invite-invalid` | 400 | 1 |
| `SideNotUnlocked` | `side-not-unlocked` | 403 | 5 |
| `TermsNotAccepted` | `terms-not-accepted` | 403 | 5 |
| `NoticesChanged` | `notices-changed` | 409 | 1 |
| `AgeNotConfirmed` | `age-not-confirmed` | 422 | 1 |
| `UsernameRequired` | `username-required` | 403 | 1 |
| `UsernameTaken` | `username-taken` | 409 | 1 |
| `UsernameReserved` | `username-reserved` | 422 | 1 |
| `UsernameInvalid` | `username-invalid` | 422 | 1 |
| `UsernameChangeTooSoon` | `username-change-too-soon` | 409 | 1 |
| `MessageHoldsContactDetails` | `message-holds-contact-details` | 422 | 1 |
| `MessagesBlocked` | `messages-blocked` | 409 | 1 |
| `MessagesRestricted` | `messages-restricted` | 403 | 1 |
| `TooManyMessages` | `too-many-messages` | 429 | 1 |
| `FreshSignInRequired` | `fresh-sign-in-required` | 403 | 1 |
| `NumberCheckRequired` | `number-check-required` | 403 | 1 |
| `EmailRequired` | `email-required` | 403 | 1 |
| `AccountCheckRequired` | `account-check-required` | 403 | 1 |
| `NumberRefused` | `number-refused` | 403 | 1 |
| `LastWayIn` | `last-way-in` | 409 | 1 |
| `EmailKept` | `email-kept` | 409 | 1 |
| `PhoneCodesPaused` | `phone-codes-paused` | 503 | 1 |
| `EmailCodesPaused` | `email-codes-paused` | 503 | 1 |
| `EmailCodeNotSent` | `email-code-not-sent` | 503 | 1 |
| `EmailCodeWrong` | `email-code-wrong` | 400 | 1 |
| `EmailCodeEnded` | `email-code-ended` | 410 | 1 |
| `AccountHasHistory` | `account-has-history` | 409 | 1 |
| `SignInProofInvalid` | `sign-in-proof-invalid` | 400 | 1 |
| `ExportInProgress` | `export-in-progress` | 409 | 1 |
| `ExportTooSoon` | `export-too-soon` | 429 | 1 |
| `DeletionBlocked` | `deletion-blocked` | 409 | 1 |
| `DeletionAlreadyRequested` | `deletion-already-requested` | 409 | 1 |
| `DeletionLinkInvalid` | `deletion-link-invalid` | 400 | 1 |
| `NoDeletionPending` | `no-deletion-pending` | 409 | 1 |
| `MessageLooksAutomated` | `message-looks-automated` | 422 | 1 |
| `TooManyAttempts` | `too-many-attempts` | 429 | 1 |
| `BrowserSignInRequired` | `browser-sign-in-required` | 403 | 5 |
| `ApiKeyReadOnly` | `api-key-read-only` | 403 | 1 |
| `ApiKeyScope` | `api-key-scope` | 403 | 1 |
| `KeyLimitReached` | `key-limit-reached` | 409 | 1 |
| `AccessDenied` | `access-denied` | 403 | 1 |
| `NotFound` | `not-found` | 404 | 1 |
| `MethodNotAllowed` | `method-not-allowed` | 405 | 1 |
| `NotAcceptable` | `not-acceptable` | 406 | 1 |
| `UnsupportedMediaType` | `unsupported-media-type` | 415 | 1 |
| `NotificationLocked` | `notification-locked` | 422 | 1 |
| `TooManyApiKeys` | `too-many-api-keys` | 409 | 1 |
| `AuthorizationPending` | `authorization-pending` | 400 | 1 |
| `HostLinkDenied` | `host-link-denied` | 400 | 1 |
| `HostLinkExpired` | `host-link-expired` | 400 | 1 |
| `HostLinkApproved` | `host-link-approved` | 409 | 1 |
| `CliLoginExpired` | `cli-login-expired` | 400 | 1 |
| `RateLimited` | `rate-limited` | 429 | 6 |
| `IdempotencyKeyInvalid` | `idempotency-key-invalid` | 400 | 1 |
| `RequestInProgress` | `request-in-progress` | 409 | 1 |
| `SecretShownOnce` | `secret-shown-once` | 409 | 1 |
| `IdempotencyKeyReused` | `idempotency-key-reused` | 422 | 1 |
| `VersionRequired` | `version-required` | 428 | 1 |
| `VersionStale` | `version-stale` | 412 | 1 |
| `InsufficientCredit` | `insufficient-credit` | 402 | 3 |
| `NoGpuFree` | `no-gpu-free` | 409 | 4 |
| `GpuGone` | `gpu-gone` | 409 | 4 |
| `GpuPriceChanged` | `gpu-price-changed` | 409 | 1 |
| `GpuCannotRun` | `gpu-cannot-run` | 409 | 1 |
| `OwnGpu` | `own-gpu` | 409 | 1 |
| `RatesChanged` | `rates-changed` | 409 | 1 |
| `CountryNotOpen` | `country-not-open` | 403 | 1 |
| `CountryChangeRefused` | `country-change-refused` | 409 | 1 |
| `AccountUnderReview` | `account-under-review` | 409 | 1 |
| `SessionNotCancellable` | `session-not-cancellable` | 409 | 1 |
| `SessionNotRunning` | `session-not-running` | 409 | 1 |
| `OutputsNotReady` | `outputs-not-ready` | 409 | 1 |
| `InputNotAccepted` | `input-not-accepted` | 400 | 1 |
| `SiteNotAllowed` | `site-not-allowed` | 400 | 1 |
| `TokenInParameter` | `token-in-parameter` | 400 | 1 |
| `SecretsUnavailable` | `secrets-unavailable` | 503 | 1 |
| `TooManySecrets` | `too-many-secrets` | 409 | 1 |
| `SecretInUse` | `secret-in-use` | 409 | 1 |
| `InputNotUsable` | `input-not-usable` | 422 | 1 |
| `InputRequired` | `input-required` | 400 | 1 |
| `InputTooLarge` | `input-too-large` | 400 | 1 |
| `UploadNotReady` | `upload-not-ready` | 409 | 1 |
| `UploadPartsInvalid` | `upload-parts-invalid` | 400 | 1 |
| `UploadInUse` | `upload-in-use` | 409 | 1 |
| `UploadQuotaExceeded` | `upload-quota-exceeded` | 409 | 1 |
| `StorageFull` | `storage-full` | 409 | 1 |
| `TooManyNewSessions` | `too-many-new-sessions` | 429 | 6 |
| `TooManySessions` | `too-many-sessions` | 409 | 1 |
| `TooManyStreams` | `too-many-streams` | 429 | 1 |
| `PaymentsUnavailable` | `payments-unavailable` | 503 | 1 |
| `TopUpOutOfLimits` | `top-up-out-of-limits` | 422 | 1 |
| `TooManyFailedPayments` | `too-many-failed-payments` | 429 | 1 |
| `PaymentNotVerified` | `payment-not-verified` | 422 | 1 |
| `RefundAlreadyRequested` | `refund-already-requested` | 409 | 1 |
| `NothingToRefund` | `nothing-to-refund` | 422 | 1 |
| `BillingDetailsRequired` | `billing-details-required` | 409 | 1 |
| `PanRequired` | `pan-required` | 409 | 1 |
| `VerifiedPanRequired` | `verified-pan-required` | 403 | 1 |
| `ImageNotReady` | `image-not-ready` | 409 | 1 |
| `ImageBlocked` | `image-blocked` | 422 | 1 |
| `PayoutsUnavailable` | `payouts-unavailable` | 503 | 1 |
| `PanNotVerified` | `pan-not-verified` | 409 | 1 |
| `PanAlreadyVerified` | `pan-already-verified` | 409 | 1 |
| `TooManyUpiChecks` | `too-many-upi-checks` | 429 | 1 |
| `UpiCheckNotUsable` | `upi-check-not-usable` | 409 | 1 |
| `PayoutInProgress` | `payout-in-progress` | 409 | 1 |
| `HostBusy` | `host-busy` | 409 | 1 |
| `HostRemoved` | `host-removed` | 410 | 1 |
| `HostNoGpu` | `host-no-gpu` | 409 | 1 |
| `HostOffline` | `host-offline` | 409 | 1 |
| `SelfTestRunning` | `self-test-running` | 409 | 1 |
| `SelfTestLimit` | `self-test-limit` | 429 | 1 |
| `PauseTooLong` | `pause-too-long` | 400 | 1 |
| `NoAgentRelease` | `no-agent-release` | 404 | 1 |
| `InstallEventsFull` | `install-events-full` | 422 | 1 |
| `RequestTooLarge` | `request-too-large` | 413 | 1 |
| `SessionNotRateable` | `session-not-rateable` | 409 | 1 |
| `RatingClosed` | `rating-closed` | 409 | 1 |
| `ReportWindowClosed` | `report-window-closed` | 409 | 1 |
| `ReportAlreadyOpen` | `report-already-open` | 409 | 1 |
| `ReportAlreadyMade` | `report-already-made` | 409 | 1 |
| `AdminCodeInvalid` | `admin-code-invalid` | 400 | 1 |
| `SecondFactorExists` | `second-factor-exists` | 409 | 1 |
| `SecondFactorMissing` | `second-factor-missing` | 409 | 1 |
| `AdminPermissionRequired` | `admin-permission-required` | 403 | 1 |
| `StepUpRequired` | `step-up-required` | 403 | 1 |
| `PasskeyNotAccepted` | `passkey-not-accepted` | 400 | 1 |
| `ActionRefused` | `action-refused` | 409 | 1 |
| `Paused` | `paused` | 503 | 1 |
| `Maintenance` | `maintenance` | 503 | 1 |
| `StorageUnavailable` | `storage-unavailable` | 503 | 1 |
| `InternalError` | `internal-error` | 500 | 1 |

And the SDK's own: `NotSignedIn` (no key found; 5), `NetworkError` (7), `UsageError` (the arguments don't fit the template, found before anything is uploaded; 2), `ServerError`, `SessionNotCompleted` (carries the session) and `WaitTimeout`.
