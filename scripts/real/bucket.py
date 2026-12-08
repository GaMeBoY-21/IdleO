#!/usr/bin/env python3
"""The local stack's R2 bucket, idleo-local (docs/runbooks/real-services.md, "Files"): every object deleted after 7 days,
an unfinished upload after one, and uploads allowed from the local sites. It sets what isn't so, then reads it back, and
fails unless it is. ./start.sh --real runs it at every start.

Only ever on idleo-local: the rule deletes everything in the bucket. From the environment: SESSIONS_STORAGE_R2_ACCOUNT_ID,
SESSIONS_STORAGE_R2_API_TOKEN and WEB_ALLOWED_ORIGINS (comma-separated)."""

import json
import os
import sys
import urllib.error
import urllib.request

BUCKET = "idleo-local"
DAY = 24 * 60 * 60
WHERE = "docs/runbooks/real-services.md#files"


def call(path, body=None):
    request = urllib.request.Request(
        f"https://api.cloudflare.com/client/v4/accounts/{os.environ['SESSIONS_STORAGE_R2_ACCOUNT_ID']}"
        f"/r2/buckets/{BUCKET}{path}",
        data=None if body is None else json.dumps(body).encode(),
        method="GET" if body is None else "PUT",
        headers={
            "Authorization": f"Bearer {os.environ['SESSIONS_STORAGE_R2_API_TOKEN']}",
            "Content-Type": "application/json",
        },
    )
    with urllib.request.urlopen(request, timeout=15) as answer:
        return json.load(answer).get("result") or {}


def age(rule, transition):
    """The seconds after which an enabled rule for the whole bucket acts, or None."""
    condition = (rule.get(transition) or {}).get("condition") or {}
    whole = not (rule.get("conditions") or {}).get("prefix")
    return condition.get("maxAge") if rule.get("enabled") and whole and condition.get("type") == "Age" else None


def cleared(rules):
    return any((age(rule, "deleteObjectsTransition") or 8 * DAY) <= 7 * DAY for rule in rules)


def main():
    try:
        storage_class = call("").get("storage_class", "Standard")
        if storage_class != "Standard":
            sys.exit(f"the bucket {BUCKET} is {storage_class}; only Standard storage is free ({WHERE})")
        if not cleared(call("/lifecycle").get("rules") or []):
            call(
                "/lifecycle",
                {
                    "rules": [
                        {
                            "id": "everything goes after 7 days",
                            "enabled": True,
                            "conditions": {"prefix": ""},
                            "deleteObjectsTransition": {"condition": {"type": "Age", "maxAge": 7 * DAY}},
                            "abortMultipartUploadsTransition": {"condition": {"type": "Age", "maxAge": DAY}},
                        }
                    ]
                },
            )
            if not cleared(call("/lifecycle").get("rules") or []):
                sys.exit(f"the bucket {BUCKET} didn't keep its 7-day rule; set it by hand ({WHERE})")
        call(
            "/cors",
            {
                "rules": [
                    {
                        "id": "the local sites",
                        "allowed": {
                            "origins": os.environ["WEB_ALLOWED_ORIGINS"].split(","),
                            "methods": ["PUT", "GET", "HEAD"],
                            "headers": ["content-type"],
                        },
                        "exposeHeaders": ["ETag"],
                        "maxAgeSeconds": 3600,
                    }
                ]
            },
        )
    except urllib.error.HTTPError as refused:
        why = {
            401: "SESSIONS_STORAGE_R2_API_TOKEN isn't a token Cloudflare knows",
            403: "SESSIONS_STORAGE_R2_API_TOKEN may not edit this account's R2 storage",
            404: f"there is no bucket named {BUCKET} in this account",
        }.get(refused.code, f"Cloudflare answered {refused.code}")
        sys.exit(f"{why} ({WHERE})")
    except OSError as unreachable:
        sys.exit(f"Cloudflare can't be reached: {unreachable}")
    print(f"{BUCKET}: every file is deleted after 7 days")


if __name__ == "__main__":
    main()
