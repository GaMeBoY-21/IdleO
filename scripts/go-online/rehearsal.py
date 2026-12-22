#!/usr/bin/env python3
"""What the rehearsal of going online (rehearse.sh) stands in with, on this Mac:

  rehearsal.py serve <folder> <port>          a git server for the repositories in the folder, over HTTP and on this
                                              machine alone, read only: what production's Flux follows instead of GitHub
  rehearsal.py stand-ins <deploy> <settings>  changes a copy of deploy/ to run on the Mac's cluster: only what needs the
                                              real server or a real account (the settings are a JSON object)
"""

import http.server
import ipaddress
import json
import os
import subprocess
import sys


def serve(folder, port):
    backend = os.path.join(subprocess.check_output(["git", "--exec-path"], text=True).strip(), "git-http-backend")

    class Git(http.server.BaseHTTPRequestHandler):
        def answer(self):
            path, _, query = self.path.partition("?")
            chunked = self.headers.get("Transfer-Encoding", "").lower() == "chunked"
            body = b"".join(self.chunks()) if chunked else self.rfile.read(int(self.headers.get("Content-Length") or 0))
            environment = {
                "PATH": os.environ["PATH"], "GIT_PROJECT_ROOT": folder, "GIT_HTTP_EXPORT_ALL": "1", "PATH_INFO": path,
                "QUERY_STRING": query, "REQUEST_METHOD": self.command, "CONTENT_TYPE": self.headers.get("Content-Type", ""),
                "CONTENT_LENGTH": str(len(body)), "HTTP_CONTENT_ENCODING": self.headers.get("Content-Encoding", ""),
                "GIT_PROTOCOL": self.headers.get("Git-Protocol", "")}
            done = subprocess.run([backend], input=body, env=environment, capture_output=True)
            head, _, content = done.stdout.partition(b"\r\n\r\n")
            headers = [line.split(": ", 1) for line in head.decode().split("\r\n") if ": " in line]
            status = next((int(value.split()[0]) for name, value in headers if name == "Status"), 200)
            self.send_response(status)
            for name, value in headers:
                if name != "Status":
                    self.send_header(name, value)
            self.send_header("Content-Length", str(len(content)))
            self.end_headers()
            self.wfile.write(content)

        def chunks(self):
            while size := int(self.rfile.readline().split(b";")[0], 16):
                yield self.rfile.read(size)
                self.rfile.readline()
            self.rfile.readline()

        do_GET = do_POST = answer

    http.server.ThreadingHTTPServer(("127.0.0.1", port), Git).serve_forever()


def stand_ins(deploy, settings):
    """Each change is one place in one file, and fails if the place isn't there any more."""

    def change(path, *changes):
        path = os.path.join(deploy, path)
        with open(path, encoding="utf-8") as file:
            text = file.read()
        for old, new in changes:
            if text.count(old) != 1:
                sys.exit(f"rehearsal: {os.path.relpath(path, deploy)} no longer has this once: {old!r}")
            text = text.replace(old, new)
        with open(path, "w", encoding="utf-8") as file:
            file.write(text)

    cluster = "clusters/production"
    # The deploy's outcome goes to GitHub, as a status on a real commit.
    change(f"{cluster}/kustomization.yaml", ("  - notifications.yaml\n", ""))
    # The Mac's registry, beside every repository production allows: this Mac's build of the control plane is in it, since
    # production's own images are for the server's processor.
    change(f"{cluster}/policies.yaml", ("path: ./deploy/policies/base", "path: ./deploy/policies/local"))
    # Let's Encrypt's place: a certificate authority of the rehearsal's own.
    with open(os.path.join(deploy, cluster, "idleo", "letsencrypt.yaml"), "w", encoding="utf-8") as file:
        file.write("apiVersion: cert-manager.io/v1\nkind: ClusterIssuer\nmetadata:\n  name: letsencrypt\n"
                   "spec:\n  ca:\n    secretName: rehearsal-ca\n")
    # R2's place is a container on the Mac's own network, which production's pods may not reach: that one address is let
    # through where the internet is, so the rules in force are production's own.
    storage = ipaddress.ip_network(f"{settings['storage']}/32")
    private = ipaddress.ip_network("172.16.0.0/12")
    if not storage.subnet_of(private):
        sys.exit(f"rehearsal: the storage stand-in's address, {storage}, isn't in {private}")
    around = "\n".join(f"    - {network}" for network in sorted(private.address_exclude(storage)))
    change(f"{cluster}/idleo/values.yaml", ("    - 172.16.0.0/12", around),
           ("MAIL_HOST: smtp.resend.com", f"MAIL_HOST: smtp.{settings['domain']}"))
    # This Mac's build of the same commit. The other images stay as production pins them.
    with open(os.path.join(deploy, cluster, "idleo", "release.yaml"), encoding="utf-8") as file:
        pinned = file.read()

    def digest_of(name):
        return next(line.split(": ")[1].strip() for line in pinned.splitlines() if line.strip().startswith(f"{name}: "))

    change(f"{cluster}/idleo/release.yaml",
           ("spec:\n  ref:\n", "spec:\n  url: oci://k3d-idleo-registry:5000/charts/idleo\n  insecure: true\n  verify: null\n  ref:\n"),
           (digest_of("digest"), settings["chart"]), (digest_of("control-plane"), settings["control-plane"]),
           ("    images:\n", "    images:\n      registry: k3d-idleo-registry:5050\n"))


if __name__ == "__main__":
    if sys.argv[1:2] == ["serve"] and len(sys.argv) == 4:
        serve(os.path.abspath(sys.argv[2]), int(sys.argv[3]))
    elif sys.argv[1:2] == ["stand-ins"] and len(sys.argv) == 4:
        stand_ins(sys.argv[2], json.loads(sys.argv[3]))
    else:
        sys.exit(__doc__)
