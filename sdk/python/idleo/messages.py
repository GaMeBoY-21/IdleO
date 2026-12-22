"""Messages with the hosts you rented from and the renters who ran on your laptops (ADR 0078).

A conversation opens by itself after a session between you that ran; there's no starting one cold. Everyone shows as
their username. Contact details and payments stay on IdleO: a message that holds them is refused.
"""

from __future__ import annotations

import builtins
import itertools
import uuid
from collections.abc import Iterator

from idleo._generated.models import (
    EditMessageRequest,
    MarkReadRequest,
    MessageThread,
    MessageThreadList,
    ReactRequest,
    SendMessageRequest,
    ThreadMessage,
    ThreadMessages,
    UnreadMessages,
)
from idleo._http import Transport, parse

PAGE = 30


def _id(value: MessageThread | ThreadMessage | str | uuid.UUID) -> uuid.UUID:
    return value.id if isinstance(value, (MessageThread, ThreadMessage)) else uuid.UUID(str(value))


def _message(thread: MessageThread | str | uuid.UUID, message: ThreadMessage | str | uuid.UUID) -> str:
    return f"/v1/messages/threads/{_id(thread)}/messages/{_id(message)}"


class Messages:
    """Your conversations (`client.messages`)."""

    def __init__(self, transport: Transport) -> None:
        self._transport = transport

    def threads(self) -> Iterator[MessageThread]:
        """Your conversations, the most recently active first, a page at a time as you read them."""
        for page in self._transport.pages("/v1/messages/threads", MessageThreadList, PAGE):
            yield from page.threads

    def thread(self, thread: MessageThread | str | uuid.UUID) -> MessageThread:
        """One conversation, with the sessions between you."""
        return self._transport.get(f"/v1/messages/threads/{_id(thread)}", MessageThread)

    def for_session(self, session_id: str | uuid.UUID) -> MessageThread:
        """The conversation a session of yours belongs to: with its host, or with its renter."""
        return self._transport.get(f"/v1/messages/sessions/{uuid.UUID(str(session_id))}", MessageThread)

    def iter(self, thread: MessageThread | str | uuid.UUID) -> Iterator[ThreadMessage]:
        """A conversation's messages, newest first, a page at a time as you read them."""
        path = f"/v1/messages/threads/{_id(thread)}/messages"
        before: str | None = None
        while True:
            params: dict[str, str | int | bool] = {"limit": 50}
            if before is not None:
                params["before"] = before
            page = self._transport.get(path, ThreadMessages, params)
            yield from page.messages
            if not page.next_cursor:
                return
            before = page.next_cursor

    def list(self, thread: MessageThread | str | uuid.UUID, limit: int = 20) -> builtins.list[ThreadMessage]:
        """A conversation's newest messages, up to `limit`."""
        return builtins.list(itertools.islice(self.iter(thread), limit))

    def send(
        self,
        thread: MessageThread | str | uuid.UUID,
        body: str,
        *,
        session_id: str | uuid.UUID | None = None,
        reply_to: ThreadMessage | str | uuid.UUID | None = None,
        idempotency_key: str | None = None,
    ) -> ThreadMessage:
        """Sends a message, at most 2000 characters, about one of your sessions together when `session_id` is given,
        and quoting an earlier message of the conversation when `reply_to` is.

        Run it again with the same `idempotency_key` and it won't send twice.
        """
        request = SendMessageRequest(
            body=body,
            session_id=uuid.UUID(str(session_id)) if session_id else None,
            reply_to=_id(reply_to) if reply_to else None,
        )
        return self._transport.post(
            f"/v1/messages/threads/{_id(thread)}/messages",
            ThreadMessage,
            request,
            idempotency_key or str(uuid.uuid4()),
        )

    def edit(
        self, thread: MessageThread | str | uuid.UUID, message: ThreadMessage | str | uuid.UUID, body: str
    ) -> ThreadMessage:
        """Changes the words of your own message, for up to 15 minutes after you sent it. It then shows as edited."""
        request = EditMessageRequest(body=body).model_dump(mode="json", by_alias=True)
        response = self._transport.call("PATCH", _message(thread, message), json=request)
        return parse(ThreadMessage, response)

    def delete(
        self,
        thread: MessageThread | str | uuid.UUID,
        message: ThreadMessage | str | uuid.UUID,
        *,
        for_everyone: bool = False,
    ) -> None:
        """Deletes a message: for you only, or with `for_everyone` your own, up to an hour after you sent it."""
        self._transport.call("DELETE", _message(thread, message), params={"everyone": for_everyone})

    def react(
        self,
        thread: MessageThread | str | uuid.UUID,
        message: ThreadMessage | str | uuid.UUID,
        emoji: str | None,
    ) -> ThreadMessage:
        """Puts your one reaction on a message (👍 ❤️ 😂 😮 🙏 or ✅), or takes it off with `None`."""
        path = f"{_message(thread, message)}/reaction"
        if emoji is None:
            return parse(ThreadMessage, self._transport.call("DELETE", path))
        request = ReactRequest(emoji=emoji).model_dump(mode="json", by_alias=True)
        return parse(ThreadMessage, self._transport.call("PUT", path, json=request))

    def mark_read(self, thread: MessageThread | str | uuid.UUID, up_to: ThreadMessage | str | uuid.UUID) -> None:
        """Marks the conversation read up to one of its messages."""
        self._transport.post_raw(f"/v1/messages/threads/{_id(thread)}/read", MarkReadRequest(up_to=_id(up_to)))

    def unread(self) -> int:
        """How many messages are waiting for you, in all your conversations together (up to 99)."""
        return self._transport.get("/v1/messages/unread", UnreadMessages).unread
