#!/usr/bin/env python3
"""Whether a build of main passed its push suites (ADR 0064): the gate before the images workflow deploys it.

  scripts/deploy/suites-passed.py <commit> [--since <commit>] [--wait <minutes>]

Every workflow a push to main ran, on <commit> and on each commit after --since up to it (the release that
runs now), is judged by its newest run in that range: a later run of the same workflow saw the earlier commits too, and a
workflow a commit didn't touch ran on an earlier one. Each must have succeeded. The images workflow isn't judged: its
build is the release itself, published only once its scan passed, and verify-release.sh checks its signatures. Nor is the
pages workflow: it uploads the sites of a release that's already out.

Exit 0: every one passed. 1: one failed, or is still running (after --wait, it waits that long first), or none ran.
2: one was cancelled, which on main means a newer push replaced it before it started: that commit's own deploy follows.
Reads GitHub with the gh CLI (GH_TOKEN in a workflow), so the same check runs from a workflow or a laptop.
"""
import argparse
import datetime
import json
import os
import subprocess
import sys
import time

REPOSITORY = os.environ.get("GITHUB_REPOSITORY", "GaMeBoY-21/IdleO")
NOT_JUDGED = {".github/workflows/images.yml", ".github/workflows/pages.yml"}


def git(*arguments):
    return subprocess.run(["git", *arguments], check=True, capture_output=True, text=True).stdout.strip()


def commits(commit, since):
    """The commits to judge, newest first: <commit> alone, or those after <since> up to it."""
    if since and since != commit:
        if subprocess.run(["git", "merge-base", "--is-ancestor", since, commit]).returncode == 0:
            return git("rev-list", f"{since}..{commit}").split()
        print(f"suites: {since[:7]} isn't before {commit[:7]} on main; judging {commit[:7]} alone")
    return [commit]


def runs(judged):
    """Every push run on main for the commits: one commit asked directly, a range by the runs since its oldest commit."""
    query = ["-f", "event=push", "-f", "branch=main", "-f", "per_page=100"]
    if len(judged) == 1:
        query += ["-f", f"head_sha={judged[0]}"]
    else:
        oldest = datetime.datetime.fromtimestamp(int(git("show", "-s", "--format=%ct", judged[-1])), datetime.timezone.utc)
        query += ["-f", f"created=>={oldest:%Y-%m-%dT%H:%M:%SZ}"]
    answer = subprocess.run(
        ["gh", "api", "--paginate", "-X", "GET", f"repos/{REPOSITORY}/actions/runs", *query,
         "--jq", ".workflow_runs[] | {path, name, status, conclusion, head_sha, html_url, run_number}"],
        check=True, capture_output=True, text=True).stdout
    return [json.loads(line) for line in answer.splitlines() if line]


def newest_runs(judged):
    """Each workflow's newest push run on main within the commits (newest first)."""
    by_commit = {}
    for run in runs(judged):
        by_commit.setdefault(run["head_sha"], []).append(run)
    newest = {}
    for commit in judged:
        for run in sorted(by_commit.get(commit, []), key=lambda run: run["run_number"], reverse=True):
            if run["path"] not in NOT_JUDGED and run["path"] not in newest:
                newest[run["path"]] = run
    return newest


def describe(run):
    state = run["conclusion"] or run["status"]
    return f"{run['name']:<15} {state:<12} {run['head_sha'][:7]}  {run['html_url']}"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("commit")
    parser.add_argument("--since")
    parser.add_argument("--wait", type=float, default=0, help="minutes to wait for runs still going")
    options = parser.parse_args()
    judged = commits(options.commit, options.since)
    deadline = time.monotonic() + options.wait * 60
    while True:
        newest = newest_runs(judged)
        going = [run for run in newest.values() if run["status"] != "completed"]
        if not going or time.monotonic() >= deadline:
            break
        print(f"suites: waiting for {', '.join(sorted(run['name'] for run in going))}", flush=True)
        time.sleep(30)

    lines = [describe(run) for run in sorted(newest.values(), key=lambda run: run["name"])]
    report = "\n".join(lines)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as out:
            out.write(f"Push suites for {options.commit[:7]} ({len(judged)} commits):\n\n```\n{report}\n```\n")
    print(report, flush=True)
    if not newest:
        print(f"suites: no push suite ran on {options.commit[:7]} or before it in the range", file=sys.stderr)
        return 1
    unfinished = [run for run in newest.values() if run["status"] != "completed"]
    failed = [run for run in newest.values() if run["status"] == "completed"
              and run["conclusion"] not in ("success", "cancelled")]
    cancelled = [run for run in newest.values() if run["conclusion"] == "cancelled"]
    if failed:
        names = ", ".join(sorted(run["name"] for run in failed))
        print(f"suites: FAIL: {names} didn't pass on {options.commit[:7]}", file=sys.stderr)
        return 1
    if unfinished:
        names = ", ".join(sorted(run["name"] for run in unfinished))
        print(f"suites: FAIL: {names} still running on {options.commit[:7]}", file=sys.stderr)
        return 1
    if cancelled:
        names = ", ".join(sorted(run["name"] for run in cancelled))
        print(f"suites: {names} cancelled on {options.commit[:7]}: a newer push replaced it", file=sys.stderr)
        return 2
    print(f"suites: PASS: every push suite passed on {options.commit[:7]}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
