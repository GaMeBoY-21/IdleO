#!/usr/bin/env python3
"""What the tunnel of ./start.sh --real leads to (docs/runbooks/real-services.md, "Webhooks"): the providers' webhooks and
nothing else of this machine. A POST to one of PATHS goes on to the control plane, byte for byte, as its signature needs;
everything else is a 404 here. Usage: webhooks.py PORT CONTROL_PLANE_PORT"""

import http.client
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PATHS = {
    "/v1/payments/razorpay/webhook",
    "/v1/payouts/razorpayx/webhook",
    "/v1/email-events/resend",
}
HEADERS = ("content-type", "x-razorpay-signature", "x-razorpay-event-id", "svix-id", "svix-timestamp", "svix-signature")
MOST_BYTES = 1024 * 1024


class Webhooks(BaseHTTPRequestHandler):
    timeout = 15

    def answer(self, status, body=b""):
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)
        self.close_connection = True

    def do_GET(self):
        self.answer(404)

    def do_POST(self):
        length = self.headers.get("Content-Length", "")
        if self.path not in PATHS:
            self.answer(404)
            return
        if not length.isdigit() or int(length) > MOST_BYTES:
            self.answer(413)
            return
        control_plane = http.client.HTTPConnection("localhost", int(sys.argv[2]), timeout=30)
        try:
            headers = {name: self.headers[name] for name in HEADERS if name in self.headers}
            control_plane.request("POST", self.path, self.rfile.read(int(length)), headers)
            answer = control_plane.getresponse()
            self.answer(answer.status, answer.read())
        except OSError:
            # The provider tries again later.
            self.answer(502)
        finally:
            control_plane.close()


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Webhooks).serve_forever()
