"""A folder of files, or one file, uploaded straight to storage (ADR 0019, ADR 0022), as home internet allows: the same
steps as the command line's (cli/src/upload.rs) and the web app's.

- `POST /v1/uploads` opens it with each file's path and size, asking to send it in pieces (ADR 0104);
- links are signed on demand (`POST /v1/uploads/{id}/piece-urls`), a hundred at a time, so 2,560 pieces never ask
  for 2,560 links at once; each piece is a slice of its file, never the whole file in memory, PUT three at a time;
- each piece is then recorded with its length and SHA-256 (`POST /v1/uploads/{id}/pieces`), a few seconds' worth to a
  call, and the upload is ready once every piece is. The server remembers which it has, so running the same call again
  opens the same upload with the same Idempotency-Key and sends only the rest;
- an upload opened before pieces (or by a server without them) is sent in parts instead, as it always was: each ETag
  is remembered in a file as it arrives (`_resume.py`), and every file completed at the end;
- for a booking, the record outlives the upload until the booking has been answered, so a re-run after a lost answer
  opens the same, ready upload and books with the same upload id;
- a failed send is retried three times with backoff; an expired link (403) gets a fresh one.
"""

from __future__ import annotations

import hashlib
import threading
import time
from collections.abc import Callable, Sequence
from concurrent.futures import FIRST_EXCEPTION, ThreadPoolExecutor, wait
from dataclasses import dataclass
from pathlib import Path
from typing import TypeVar

import httpx

from idleo._files import LocalFile, collect, fingerprint, part_range
from idleo._generated.models import (
    CompletedFile,
    CompleteUploadRequest,
    CreateUploadRequest,
    Encoding,
    Layout,
    PartLinksRequest,
    PartNumber,
    PieceLinkRequest,
    PieceLinksRequest,
    RecordedPieces,
    RecordPiecesRequest,
    SentPiece,
    Status,
    UploadDetail,
    UploadedPart,
    UploadFileRequest,
    UploadPartLinks,
    UploadPieceLinks,
)
from idleo._http import Transport
from idleo._problem import IdleoError, NetworkError
from idleo._resume import ResumeStore, Unfinished, new_key

CONCURRENCY = 3
#: The most part links, and the most files to complete, one request takes, as the API allows.
PER_REQUEST = 100
RETRIES = 3
#: How long sent pieces wait to be recorded together, so a long upload stays well inside the API's request limit.
RECORD_EVERY = 5.0
T = TypeVar("T")

#: Called now and then with (label, bytes sent, bytes in all); `label` is the input's name.
OnProgress = Callable[[str, int, int], None]
OnNote = Callable[[str], None]


@dataclass(frozen=True)
class Uploaded:
    """An upload that is ready, and the fingerprint its record is kept under."""

    id: str
    fingerprint: str


class _Links:
    """Part links already asked for, by file path and part number."""

    def __init__(self, transport: Transport, upload_id: str, todo: list[tuple[str, int]]) -> None:
        self._transport = transport
        self._id = upload_id
        self._todo = todo
        self._known: dict[tuple[str, int], str] = {}
        self._lock = threading.Lock()

    def url(self, path: str, number: int) -> str:
        """The link for one part, asking for it and the file's next parts still to send, a hundred at most."""
        with self._lock:
            if (path, number) in self._known:
                return self._known[(path, number)]
            wanted = [number]
            wanted += [n for p, n in self._todo if p == path and n != number and (p, n) not in self._known]
            body = PartLinksRequest(path=path, part_numbers=[PartNumber(n) for n in wanted[:PER_REQUEST]])
            links = self._transport.post(f"/v1/uploads/{self._id}/part-urls", UploadPartLinks, body)
            for link in links.parts:
                self._known[(path, link.number)] = link.url
            if (path, number) not in self._known:
                raise IdleoError(f"the API sent no link for part {number} of {path}")
            return self._known[(path, number)]

    def forget(self, path: str, number: int) -> None:
        with self._lock:
            self._known.pop((path, number), None)


def _patiently(transport: Transport, call: Callable[[], T]) -> T:
    """What `call` answers, waiting out the API's request limit a few times."""
    for _ in range(RETRIES):
        try:
            return call()
        except IdleoError as error:
            if error.retry_after is None:
                raise
            transport.sleep(error.retry_after)
    return call()


class _PieceLinks:
    """Piece links already asked for, by file path and piece number."""

    def __init__(self, transport: Transport, upload_id: str, todo: list[tuple[str, int, int]]) -> None:
        self._transport = transport
        self._id = upload_id
        self._todo = todo
        self._at = {(path, number): index for index, (path, number, _) in enumerate(todo)}
        self._known: dict[tuple[str, int], str] = {}
        self._lock = threading.Lock()

    def url(self, path: str, number: int) -> str:
        """The link for one piece, asking for it and the next still to send, a hundred at most."""
        with self._lock:
            if (path, number) not in self._known:
                wanted = [
                    PieceLinkRequest(path=p, number=n, stored_bytes=length)
                    for p, n, length in self._todo[self._at[(path, number)] :]
                    if (p, n) not in self._known
                ]
                body = PieceLinksRequest(pieces=wanted[:PER_REQUEST])
                links = _patiently(
                    self._transport,
                    lambda: self._transport.post(f"/v1/uploads/{self._id}/piece-urls", UploadPieceLinks, body),
                )
                for link in links.pieces:
                    self._known[(link.path, link.number)] = link.url
            if (path, number) not in self._known:
                raise IdleoError(f"the API sent no link for piece {number} of {path}")
            return self._known[(path, number)]

    def forget(self, path: str, number: int) -> None:
        with self._lock:
            self._known.pop((path, number), None)


class _Recorder:
    """Sent pieces, recorded with the API: the first at once, so an upload cut off early keeps what it sent, then a few
    seconds' worth at a time."""

    def __init__(self, transport: Transport, upload_id: str) -> None:
        self._transport = transport
        self._id = upload_id
        self._waiting: list[SentPiece] = []
        self._since: float | None = None
        self._lock = threading.Lock()

    def add(self, piece: SentPiece) -> None:
        with self._lock:
            self._waiting.append(piece)
            due = self._since is None or time.monotonic() - self._since >= RECORD_EVERY
            if due or len(self._waiting) >= PER_REQUEST:
                self._record()

    def flush(self) -> None:
        with self._lock:
            self._record()

    def _record(self) -> None:
        self._since = time.monotonic()
        if not self._waiting:
            return
        body = RecordPiecesRequest(pieces=self._waiting[:PER_REQUEST])
        _patiently(
            self._transport,
            lambda: self._transport.post(f"/v1/uploads/{self._id}/pieces", RecordedPieces, body),
        )
        del self._waiting[:PER_REQUEST]


class _Progress:
    """Bytes storage has taken, reported about once a second."""

    def __init__(self, label: str, base: int, total: int, on_progress: OnProgress | None) -> None:
        self._label, self._sent, self._total, self._on = label, base, total, on_progress
        self._last = 0.0
        self._lock = threading.Lock()

    def add(self, size: int) -> None:
        with self._lock:
            self._sent += size
            now = time.monotonic()
            if self._on and (now - self._last >= 1 or self._sent >= self._total):
                self._last = now
                self._on(self._label, self._sent, self._total)


class Uploader:
    def __init__(
        self,
        transport: Transport,
        resume: ResumeStore,
        on_progress: OnProgress | None = None,
        on_note: OnNote | None = None,
    ) -> None:
        self._transport = transport
        self._resume = resume
        self._on_progress = on_progress
        self._note = on_note or (lambda _text: None)

    def upload(self, root: Path, label: str, *, keep_record: bool = False) -> Uploaded:
        """Uploads what's at `root`, or carries on with it; the upload once it's ready. With `keep_record`, its record
        stays until the caller forgets it (a booking does, once answered); otherwise it goes once the upload is
        ready."""
        name, files = collect(root)
        fp = fingerprint(name, files)
        total = sum(file.size for file in files)
        specs = CreateUploadRequest(
            name=name,
            files=[UploadFileRequest(path=f.path, size_bytes=f.size) for f in files],
            layout=Layout.pieces,
        )
        self._note(f"{label}: {len(files)} file(s), {total:,} bytes")
        opened, record = self._open(fp, specs)
        upload_id = str(opened.upload.id)
        record.upload_id = upload_id
        if opened.upload.status == Status.ready:
            if not keep_record:
                self._resume.forget(fp)
            self._note(f"{label}: already uploaded")
            return Uploaded(upload_id, fp)
        by_path = {file.path: file for file in files}
        if opened.upload.piece_size_bytes is not None:
            self._send_pieces(opened, opened.upload.piece_size_bytes, by_path, label, total)
        else:
            self._send_parts(fp, opened, record, by_path, label, total)
        if not keep_record:
            self._resume.forget(fp)
        self._note(f"{label}: uploaded {total:,} bytes")
        return Uploaded(upload_id, fp)

    def _send_pieces(
        self, opened: UploadDetail, piece_size: int, by_path: dict[str, LocalFile], label: str, total: int
    ) -> None:
        """Every piece storage doesn't have yet, sent and recorded."""
        upload_id = str(opened.upload.id)
        todo: list[tuple[str, int, int]] = []
        base = 0
        for file in opened.files:
            arrived = set(file.arrived_pieces)
            for number in range(1, file.piece_count + 1):
                start, end = part_range(number, piece_size, file.size_bytes)
                if number in arrived:
                    base += end - start
                else:
                    todo.append((file.path, number, end - start))
        links = _PieceLinks(self._transport, upload_id, todo)
        recorder = _Recorder(self._transport, upload_id)
        progress = _Progress(label, base, total, self._on_progress)

        def send(path: str, number: int, length: int) -> None:
            digest = self._send_piece(links, by_path[path], number, piece_size, progress)
            recorder.add(
                SentPiece(
                    path=path,
                    number=number,
                    original_bytes=length,
                    stored_bytes=length,
                    sha256=digest,
                    encoding=Encoding.plain,
                )
            )

        self._all(send, todo)
        recorder.flush()

    def _send_parts(
        self,
        fp: str,
        opened: UploadDetail,
        record: Unfinished,
        by_path: dict[str, LocalFile],
        label: str,
        total: int,
    ) -> None:
        """Every part the record doesn't have, sent, and every unfinished file completed."""
        upload_id = str(opened.upload.id)
        part_size = opened.upload.part_size_bytes

        # What storage still needs: every part of every unfinished file that the record doesn't have.
        todo: list[tuple[str, int]] = []
        base = 0
        left: list[str] = []
        for file in opened.files:
            if file.done:
                base += file.size_bytes
                continue
            left.append(file.path)
            taken = record.parts.setdefault(file.path, {})
            for number in range(1, file.part_count + 1):
                if number in taken:
                    start, end = part_range(number, part_size, file.size_bytes)
                    base += end - start
                else:
                    todo.append((file.path, number))

        links = _Links(self._transport, upload_id, todo)
        progress = _Progress(label, base, total, self._on_progress)
        lock = threading.Lock()

        def send(path: str, number: int) -> None:
            etag = self._send_part(links, by_path[path], number, part_size, progress)
            with lock:
                record.parts.setdefault(path, {})[number] = etag
                self._resume.write(fp, record)

        self._all(send, todo)
        self._complete(upload_id, left, record)

    def _all(self, send: Callable[..., None], todo: Sequence[tuple[object, ...]]) -> None:
        """Sends everything, a few at a time, stopping at the first that can't be sent."""
        with ThreadPoolExecutor(max_workers=CONCURRENCY) as pool:
            futures = [pool.submit(send, *one) for one in todo]
            done = wait(futures, return_when=FIRST_EXCEPTION)
            for future in done.done:
                if future.exception():
                    for other in futures:
                        other.cancel()
                    raise future.exception()  # type: ignore[misc]

    def _open(self, fp: str, specs: CreateUploadRequest) -> tuple[UploadDetail, Unfinished]:
        """The upload these files went to before, if one is remembered and still wanted, opened again with its key;
        else a new one."""
        saved = self._resume.read(fp)
        if saved:
            try:
                again = self._transport.post("/v1/uploads", UploadDetail, specs, saved.key)
                if str(again.upload.id) == saved.upload_id and again.upload.status in (Status.pending, Status.ready):
                    self._note("carrying on from where it stopped")
                    return again, saved
            except NetworkError:
                raise
            except IdleoError:
                pass  # Gone, failed or refused: start over.
            self._resume.forget(fp)
        key = new_key()
        opened = self._transport.post("/v1/uploads", UploadDetail, specs, key)
        record = Unfinished(upload_id=str(opened.upload.id), key=key)
        self._resume.write(fp, record)
        return opened, record

    def _send_part(self, links: _Links, file: LocalFile, number: int, part_size: int, progress: _Progress) -> str:
        """Sends one part; the ETag storage gave it."""

        def etag(response: httpx.Response, _body: bytes) -> str:
            value: str | None = response.headers.get("ETag")
            if not value:
                raise IdleoError("storage didn't say it had the part (no ETag)")
            return value

        return self._send(links, file, number, part_size, progress, f"part {number} of {file.path}", etag)

    def _send_piece(
        self, links: _PieceLinks, file: LocalFile, number: int, piece_size: int, progress: _Progress
    ) -> str:
        """Sends one piece; the SHA-256 of what was sent."""

        def digest(_response: httpx.Response, body: bytes) -> str:
            return hashlib.sha256(body).hexdigest()

        return self._send(links, file, number, piece_size, progress, f"piece {number} of {file.path}", digest)

    def _send(
        self,
        links: _Links | _PieceLinks,
        file: LocalFile,
        number: int,
        size: int,
        progress: _Progress,
        what: str,
        taken: Callable[[httpx.Response, bytes], str],
    ) -> str:
        start, end = part_range(number, size, file.size)
        failures = 0
        refreshes = 0
        while True:
            url = links.url(file.path, number)
            with file.source.open("rb") as handle:
                handle.seek(start)
                body = handle.read(end - start)
            try:
                response = self._transport.transfers.put(url, content=body)
                status = response.status_code
            except httpx.TransportError as error:
                status, why = 0, f"{type(error).__name__}"
            else:
                why = f"storage answered {status}"
                if response.is_success:
                    result = taken(response, body)
                    progress.add(end - start)
                    return result
            if status == 403 and refreshes < RETRIES:
                # The link has expired: forget it, so the next try asks for a fresh one.
                refreshes += 1
                links.forget(file.path, number)
                continue
            failures += 1
            if failures > RETRIES:
                raise NetworkError(f"{what} couldn't be sent: {why}")
            self._transport.sleep(2 ** (failures - 1))

    def _complete(self, upload_id: str, left: list[str], record: Unfinished) -> None:
        finished = [
            CompletedFile(
                path=path,
                parts=[UploadedPart(number=n, etag=etag) for n, etag in sorted(record.parts.get(path, {}).items())],
            )
            for path in left
        ]
        for start in range(0, len(finished), PER_REQUEST):
            batch = CompleteUploadRequest(files=finished[start : start + PER_REQUEST])
            self._transport.post_raw(f"/v1/uploads/{upload_id}/complete", batch)
