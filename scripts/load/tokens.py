#!/usr/bin/env python3
"""The load's sign-ins: a token for each seeded renter, as one JSON list, for api.js to share between its virtual users.

Made before k6 starts because what k6's own setup() returns is copied into every virtual user: 6,000 tokens in 3,000 of them
was 6 GB, and the machine killed the cluster to make room.

    scripts/load/tokens.py <sign-in url> <renters>
"""
import concurrent.futures
import json
import sys
import time
import urllib.parse
import urllib.request

sign_in, renters = sys.argv[1], int(sys.argv[2])


def token(n):
    form = {
        "grant_type": "client_credentials",
        "client_id": f"load-{n}",
        "client_secret": "unused",
        "scope": "openid",
        "auth_time": str(int(time.time()) - 60),
    }
    with urllib.request.urlopen(f"{sign_in}/token", urllib.parse.urlencode(form).encode(), timeout=30) as answer:
        return json.load(answer)["access_token"]


with concurrent.futures.ThreadPoolExecutor(16) as pool:
    json.dump(list(pool.map(token, range(renters))), sys.stdout)
