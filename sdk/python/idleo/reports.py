"""Reporting a problem with a session that ended, and what we did about it (ADR 0028)."""

from __future__ import annotations

import builtins
import itertools
import uuid
from collections.abc import Iterator

from idleo._generated.models import CreateDisputeRequest, DisputePage, DisputeResponse
from idleo._http import Transport
from idleo._problem import UsageError

#: What can be wrong with a session.
REASONS = ("didnt_start", "failed", "slow", "host_stopped", "wrong_output", "charged_wrong", "other")
PAGE = 50


class Reports:
    """Your reports (`client.reports`). `session.report()` makes one."""

    def __init__(self, transport: Transport) -> None:
        self._transport = transport

    def create(self, session_id: str | uuid.UUID, reason: str, details: str | None = None) -> DisputeResponse:
        """Reports a problem with a session within 7 days of its end. `reason` is one of `didnt_start`, `failed`,
        `slow`, `host_stopped`, `wrong_output`, `charged_wrong` or `other`. A session is reported once."""
        if reason not in REASONS:
            raise UsageError(f"{reason!r} isn't a reason; use one of: {', '.join(REASONS)}")
        body = CreateDisputeRequest(session_id=uuid.UUID(str(session_id)), reason=reason, details=details)
        return self._transport.post("/v1/disputes", DisputeResponse, body, str(uuid.uuid4()))

    def get(self, report_id: str | uuid.UUID) -> DisputeResponse:
        """One report: its state (`open`, `refunded` or `not_refunded`), our answer, and what was given back."""
        return self._transport.get(f"/v1/disputes/{report_id}", DisputeResponse)

    def iter(self) -> Iterator[DisputeResponse]:
        """Your reports, newest first, a page at a time as you read them."""
        for page in self._transport.pages("/v1/disputes", DisputePage, PAGE):
            yield from page.disputes

    def list(self, limit: int = 20) -> builtins.list[DisputeResponse]:
        """Your newest reports, up to `limit`."""
        return builtins.list(itertools.islice(self.iter(), limit))
