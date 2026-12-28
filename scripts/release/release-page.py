#!/usr/bin/env python3
"""A release's public record, docs/site/releases/<version>/ (ADR 0094), which the website draws as /releases/<version>/
and the release workflow makes the GitHub release from:

  latest.json, latest.json.sig  the signed manifest, the exact bytes
  SHA256SUMS                    every file of the release, the programs inside the zip included
  released                      the day it was first published
  notes.md                      what changed, written by hand and committed before publishing

  release-page.py write --folder DIR --manifest FILE FILE...   publish.sh, after signing; FILEs are the release's files
  release-page.py check --folder DIR --manifest FILE DIR...    the release workflow: FILE is the feed's manifest, and
                                                               every file under the DIRs must be listed with its hash
"""

import argparse
import hashlib
import json
import pathlib
import shutil
import sys
import zipfile


def sha256(stream):
    digest = hashlib.sha256()
    for block in iter(lambda: stream.read(1 << 20), b""):
        digest.update(block)
    return digest.hexdigest()


def add(sums, name, digest):
    """One line a name: the setup program is in the zip and beside it, and must be the same bytes."""
    if sums.setdefault(name, digest) != digest:
        sys.exit(f"release-page: two different files are both called {name}")


def files_of(manifest):
    """What makes two manifests the same release: all but the share of hosts offered it, and when it was signed."""
    return {key: manifest[key] for key in ("version", "channel", "app", "distro", "setup", "min_windows_build")}


def read_sums(folder):
    lines = (folder / "SHA256SUMS").read_text().splitlines()
    return {name: digest for digest, name in (line.split("  ", 1) for line in lines)}


def write(folder, manifest, files):
    notes = folder / "notes.md"
    if not notes.is_file() or not notes.read_text().strip():
        sys.exit(f"release-page: say what changed in {notes} first")
    sums = {}
    for path in files:
        with path.open("rb") as stream:
            add(sums, path.name, sha256(stream))
        if path.suffix == ".zip":
            with zipfile.ZipFile(path) as archive:
                for member in archive.namelist():
                    with archive.open(member) as stream:
                        add(sums, member, sha256(stream))
    released = folder / "released"
    signed = json.loads(manifest.read_text())
    if (folder / "latest.json").is_file():
        # A new share of hosts signs a new manifest for the same files; other files under a published version are not it.
        if files_of(json.loads((folder / "latest.json").read_text())) != files_of(signed):
            sys.exit(f"release-page: {folder.name} is already published with other files; publish a new version")
    if not released.is_file():
        released.write_text(signed["released_at"][:10] + "\n")
    shutil.copyfile(manifest, folder / "latest.json")
    shutil.copyfile(f"{manifest}.sig", folder / "latest.json.sig")
    if files:
        (folder / "SHA256SUMS").write_text("".join(f"{sums[name]}  {name}\n" for name in sorted(sums)))


def check(folder, feed, directories):
    if not (folder / "SHA256SUMS").is_file():
        sys.exit(f"release-page: {folder} has no record of this release: commit what publish.sh wrote and push")
    here = json.loads((folder / "latest.json").read_text())
    if files_of(here) != files_of(json.loads(feed.read_text())):
        sys.exit("release-page: the website's record and the release feed name different files")
    sums = read_sums(folder)
    found = set()
    for directory in directories:
        for path in sorted(p for p in directory.iterdir() if p.is_file()):
            with path.open("rb") as stream:
                digest = sha256(stream)
            if sums.get(path.name) != digest:
                sys.exit(f"release-page: {path.name} on the feed is not the file the website lists")
            found.add(path.name)
    missing = sorted(set(sums) - found)
    # The distro's manifest and its signature are for the app's own check; the workflow doesn't fetch them.
    missing = [name for name in missing if ".manifest.json" not in name and name != "LICENSE-Inter.txt"]
    if missing:
        sys.exit(f"release-page: the website lists files the workflow didn't get: {', '.join(missing)}")
    print(f"release-page: {len(found)} files match the website's record of {folder.name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("write", "check"))
    parser.add_argument("--folder", required=True, type=pathlib.Path)
    parser.add_argument("--manifest", required=True, type=pathlib.Path)
    parser.add_argument("paths", nargs="*", type=pathlib.Path)
    args = parser.parse_args()
    if args.command == "write":
        write(args.folder, args.manifest, args.paths)
    else:
        check(args.folder, args.manifest, args.paths)


if __name__ == "__main__":
    main()
