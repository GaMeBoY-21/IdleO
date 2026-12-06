"""What we've told you: sessions that ended, your credit, your account (ADR 0026)."""

from __future__ import annotations

import builtins
import itertools
import uuid
from collections.abc import Iterator

from idleo._generated.models import InboxItem, InboxPage, ReadRequest, Unread
from idleo._http import Transport

PAGE = 50


class Notifications:
    """Your messages (`client.notifications`)."""

    def __init__(self, transport: Transport) -> None:
        self._transport = transport

    def iter(self) -> Iterator[InboxItem]:
        """Your messages, newest first, a page at a time as you read them."""
        for page in self._transport.pages("/v1/notifications", InboxPage, PAGE):
            yield from page.items

    def list(self, limit: int = 20) -> builtins.list[InboxItem]:
        """Your newest messages, up to `limit`."""
        return builtins.list(itertools.islice(self.iter(), limit))

    def mark_read(self, message: InboxItem | str | uuid.UUID, *, and_older: bool = False) -> int:
        """Marks a message as read, and with `and_older` every one before it too. Returns how many are left unread."""
        message_id = message.id if isinstance(message, InboxItem) else uuid.UUID(str(message))
        body = ReadRequest(up_to=message_id) if and_older else ReadRequest(id=message_id)
        return self._transport.post("/v1/notifications/read", Unread, body).unread
