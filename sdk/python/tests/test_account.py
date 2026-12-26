"""The rest of what a renter does: a quote before booking, files uploaded before, ratings, reports, the credit's
history, the month's usage, and messages."""

from __future__ import annotations

import httpx
import pytest
from conftest import body, session, template

from idleo._problem import UsageError

ID = "01a1765a-0000-7000-8000-0000000000%02d"
AT = "2026-12-06T10:00:00Z"


def upload(n: int) -> dict[str, object]:
    return {
        "id": ID % n,
        "name": f"model-{n}",
        "status": "ready",
        "fileCount": 2,
        "sizeBytes": 10,
        "partSizeBytes": 5,
        "createdAt": AT,
        "expiresAt": AT,
    }


def report(state: str = "open", **over: object) -> dict[str, object]:
    return {"id": ID % 1, "sessionId": ID % 2, "reason": "slow", "state": state, "createdAt": AT, **over}


def test_a_quote_sends_what_a_booking_would_and_books_nothing(fake, tmp_path):
    quote = {
        "holdPaise": 12000,
        "currency": "INR",
        "ceilingPerHour": 1200,
        "availablePaise": 5000,
        "enoughCredit": False,
        "hostsFitNow": 2,
        "gpuModels": ["NVIDIA GeForce RTX 4060 Laptop GPU"],
        "ceilingPaisePerMin": 20,
        "vramNeededMb": 8192,
        "pricePaisePerMin": {"min": 12, "max": 18},
    }
    fake.route("GET", "/v1/templates", lambda r: httpx.Response(200, json={"templates": [template()], "services": []}))
    fake.route("POST", "/v1/session-quotes", lambda r: httpx.Response(200, json=quote))
    asked = fake.client(tmp_path).sessions.quote(
        "fine-tune-simulated", inputs={"model": ID % 1, "data": "https://example.com/d.jsonl"}, max_spend_paise=12000
    )
    assert asked.hold_paise == 12000 and not asked.enough_credit
    (post,) = fake.calls("POST", "/v1/session-quotes")
    assert body(post)["inputs"] == {"model": {"uploadId": ID % 1}, "data": {"url": "https://example.com/d.jsonl"}}
    assert not fake.calls("POST", "/v1/sessions")


def test_uploads_are_listed_across_pages_read_and_deleted(fake, tmp_path):
    pages = iter([{"uploads": [upload(1), upload(2)], "nextCursor": "more"}, {"uploads": [upload(3)]}])
    fake.route("GET", "/v1/uploads", lambda r: httpx.Response(200, json=next(pages)))
    fake.route("DELETE", f"/v1/uploads/{ID % 1}", lambda r: httpx.Response(204))
    client = fake.client(tmp_path)
    assert [one.name for one in client.uploads.list()] == ["model-1", "model-2", "model-3"]
    assert fake.calls("GET", "/v1/uploads")[1].url.params["cursor"] == "more"
    client.uploads.delete(ID % 1)
    assert fake.calls("DELETE", f"/v1/uploads/{ID % 1}")


def test_a_session_is_rated_and_reported(fake, tmp_path):
    data = session("COMPLETED")
    path = f"/v1/sessions/{data['id']}"
    fake.route("GET", path, lambda r: httpx.Response(200, json=data))
    rated = {
        "sessionId": data["id"],
        "rateable": True,
        "stars": 5,
        "comment": "fast",
        "tags": ["fast", "stable"],
        "dismissed": False,
        "paused": False,
    }
    fake.route("POST", f"{path}/rating", lambda r: httpx.Response(200, json=rated))
    fake.route("POST", "/v1/disputes", lambda r: httpx.Response(201, json=report()))
    one = fake.client(tmp_path).sessions.get(data["id"])
    assert one.rate(5, "fast").stars == 5
    assert body(fake.calls("POST", f"{path}/rating")[0]) == {"stars": 5, "comment": "fast"}
    assert one.rate(5, tags=["fast", "stable"]).tags == ["fast", "stable"]
    assert body(fake.calls("POST", f"{path}/rating")[1]) == {"stars": 5, "tags": ["fast", "stable"]}
    assert one.report("slow", "half speed").state == "open"
    (post,) = fake.calls("POST", "/v1/disputes")
    assert body(post) == {"sessionId": data["id"], "reason": "slow", "details": "half speed"}
    assert post.headers["Idempotency-Key"]
    with pytest.raises(UsageError, match="isn't a reason"):
        one.report("bad")


def test_reports_say_what_was_given_back(fake, tmp_path):
    answer = report("refunded", refundPaise=150, resolutionReason="It ran at half speed.", resolvedAt=AT)
    fake.route("GET", "/v1/disputes", lambda r: httpx.Response(200, json={"disputes": [answer]}))
    (one,) = fake.client(tmp_path).reports.list()
    assert one.refund_paise == 150 and one.resolution_reason == "It ran at half speed."


def test_the_credits_history_stops_at_the_limit_and_the_month_is_summed(fake, tmp_path):
    entry = {
        "id": ID % 1,
        "kind": "topup",
        "direction": "credit",
        "amountPaise": 50000,
        "createdAt": AT,
        "reference": {"type": "topup", "id": ID % 2},
    }
    page = {"entries": [entry, entry], "nextCursor": "more"}
    fake.route("GET", "/v1/wallet/transactions", lambda r: httpx.Response(200, json=page))
    usage = {"month": "2026-12", "minutes": 90, "spentPaise": 1800, "days": [], "currency": "INR"}
    fake.route("GET", "/v1/usage", lambda r: httpx.Response(200, json=usage))
    client = fake.client(tmp_path)
    assert [one.amount_paise for one in client.credit_history(limit=2)] == [50000, 50000]
    (asked,) = fake.calls("GET", "/v1/wallet/transactions")
    # The ledger's pages are at most 50: a larger one is refused.
    assert asked.url.params["limit"] == "50"
    assert client.usage().spent_paise == 1800


def test_messages_are_read_one_at_a_time_or_with_everything_older(fake, tmp_path):
    item = {
        "id": ID % 1,
        "kind": "low-credit",
        "title": "Your credit is running low",
        "body": "b",
        "link": "/credit/",
        "site": "app",
        "read": False,
        "createdAt": AT,
    }
    fake.route("GET", "/v1/notifications", lambda r: httpx.Response(200, json={"items": [item], "unread": 4}))
    fake.route("POST", "/v1/notifications/read", lambda r: httpx.Response(200, json={"unread": 3}))
    client = fake.client(tmp_path)
    (one,) = client.notifications.list()
    assert client.notifications.mark_read(one) == 3
    client.notifications.mark_read(one, and_older=True)
    first, second = fake.calls("POST", "/v1/notifications/read")
    assert body(first) == {"id": ID % 1}
    assert body(second) == {"upTo": ID % 1}
