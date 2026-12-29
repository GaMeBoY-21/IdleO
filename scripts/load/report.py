#!/usr/bin/env python3
"""What a load test saw (scripts/load/run.sh): the API's times by kind and phase against their budgets, the slowest routes, the
agents' streams, and the most each pod used. Reads the run's folder; prints text.

    report.py RUN                                    what one run saw
    report.py --compare CANDIDATE BASELINE CANDIDATE   a release against another on one machine (scripts/load/compare.sh)
    report.py --scans RUN                            exits 0 if a hot statement reads a whole growing table, 1 if none does

A comparison fails on a regression: a figure that both of the candidate's runs, one before the baseline's and one after,
make more than 15% worse than the baseline's, and by more than its floor (20 ms for a time). Asking it of both cancels what
the data the runs leave behind does to the later ones; runners differ too much for any figure to mean much on its own."""
import json
import pathlib
import re
import sys

BUDGETS = {"read": 150, "write": 300, "booking": 500, "admin": 150}
#: The tables that grow without end, or with every person, session or minute: a statement that reads one of them whole
#: is missing an index (plans.txt, from plans.sql).
GROWING = {
    "ledger_entries", "reservation_changes", "reservations", "settlement_items", "credit_lots", "payment_events",
    "agent_commands", "usage_minutes", "metered_sessions", "metered_attempts", "settlement_parts", "event_publication",
    "notifications", "sessions", "attempts", "session_events", "session_inputs", "lease_coverage", "uploads",
    "upload_files", "users", "external_identities", "audit_log", "security_events", "idempotency_keys", "ended_sessions",
}
#: A statement is hot once it cost the database this many seconds in a run.
HOT_SECONDS = 1.0
#: How much worse a figure must be, in both of the candidate's runs, to be a regression: a share, and a floor.
WORSE_BY = 0.15
FLOORS = {"ms": 20, "count": 10}


def api(folder):
    path = folder / "k6.json"
    if not path.exists():
        return ["The API's load didn't run."]
    metrics = json.loads(path.read_text())["metrics"]
    lines = [f"{'':10}{'steady p95':>12}{'peak p95':>12}{'budget':>10}"]
    for kind, budget in BUDGETS.items():
        times = []
        for phase in ("steady", "peak"):
            found = metrics.get(f"http_req_duration{{kind:{kind},scenario:{phase}}}", {})
            times.append(found.get("p(95)"))
        shown = "".join(f"{'—' if t is None else f'{t:.0f} ms':>12}" for t in times)
        missed = "  MISSED" if any(t is not None and t >= budget for t in times) else ""
        lines.append(f"{kind:10}{shown}{budget:>7} ms{missed}")

    routes = []
    for name, found in metrics.items():
        if name.startswith("http_req_duration{name:") and found.get("max"):
            routes.append((found["p(95)"], found["med"], name.removeprefix("http_req_duration{name:").removesuffix(",scenario:peak}")))
    lines.append("the slowest at the peak, p95 (median):")
    lines += [f"  {p95:>6.0f} ms ({median:.0f}) {route}" for p95, median, route in sorted(routes, reverse=True)[:8]]

    def count(name):
        return int(metrics.get(name, {}).get("count", 0))

    failures = {name[len("failures{status:"):-1]: int(found.get("count", 0)) for name, found in metrics.items() if name.startswith("failures{")}
    told = ", ".join(f"{n} {'without an answer' if status == '0' else status}" for status, n in failures.items() if n)
    lines.append(
        f"{count('http_reqs')} requests, {count('failures')} failed{f' ({told})' if told else ''}, {count('deliberate_429s')} deliberate 429s, "
        f"{count('dropped_iterations')} never sent because the server was too slow"
    )
    return lines


def agents(folder):
    path = folder / "agents.jsonl"
    rows = [json.loads(line) for line in path.read_text().splitlines() if line.startswith("{")] if path.exists() else []
    if not rows:
        return ["No agents."]
    last = rows[-1]
    return [
        f"{last['most_connected']} streams at most, {last['lost']} lost, {last['refused']} refused; Welcome p95 {last['welcome_p95_ms']} ms",
        f"{last['heartbeats']} heartbeats, {max(row['running'] for row in rows)} sessions running at most, {last['usage']} usage minutes; "
        f"acks p95 {last['ack_p95_ms']} ms, p99 {last['ack_p99_ms']} ms",
    ]


def pods(folder):
    most = {}
    for line in (folder / "pods.txt").read_text().splitlines():
        parts = line.split()
        if len(parts) == 3 and parts[1].endswith("m") and parts[2].endswith("Mi"):
            cpu, memory = int(parts[1][:-1]), int(parts[2][:-2])
            before = most.get(parts[0], (0, 0))
            most[parts[0]] = (max(before[0], cpu), max(before[1], memory))
    ordered = sorted(most.items(), key=lambda pod: (pod[0].startswith("machine:"), pod[0]))
    return [f"{name.removeprefix('machine:'):45}{cpu:>7} m{memory:>7} Mi" for name, (cpu, memory) in ordered] or ["No figures for the pods."]


def figures(folder):
    """The figures a comparison judges, each (value, unit): None when the run didn't measure it."""
    found = {}
    path = folder / "k6.json"
    metrics = json.loads(path.read_text())["metrics"] if path.exists() else {}
    for kind in BUDGETS:
        for phase in ("steady", "peak"):
            found[f"{kind} p95, {phase}"] = (metrics.get(f"http_req_duration{{kind:{kind},scenario:{phase}}}", {}).get("p(95)"), "ms")
    if metrics:
        found["failed requests"] = (int(metrics.get("failures", {}).get("count", 0)), "count")
        found["requests never sent"] = (int(metrics.get("dropped_iterations", {}).get("count", 0)), "count")
    path = folder / "agents.jsonl"
    rows = [json.loads(line) for line in path.read_text().splitlines() if line.startswith("{")] if path.exists() else []
    if rows:
        found["agents' acks p95"] = (rows[-1]["ack_p95_ms"], "ms")
        found["agents' Welcome p95"] = (rows[-1]["welcome_p95_ms"], "ms")
        found["streams lost"] = (rows[-1]["lost"], "count")
    return found


def scans(folder, at_least=HOT_SECONDS):
    """The statements whose plan reads a whole growing table: (the table, the statement, its header line). Only the hot
    ones, unless told otherwise."""
    path = folder / "plans.txt"
    found, header, cost = [], "", 0.0
    for line in path.read_text().splitlines() if path.exists() else []:
        if line.startswith("### "):
            header = line[4:]
            cost = float(re.search(r"total_s=([\d.]+)", line).group(1))
            continue
        # One that costs nothing is of a table with nothing in it, which PostgreSQL reads whole whatever indexes it has.
        table = re.search(r"Seq Scan on (\w+)(?: \w+)?  \(cost=[\d.]+\.\.(?!0\.00 )", line)
        if table and table.group(1) in GROWING and cost >= at_least:
            found.append((table.group(1), header.split(" | ", 1)[-1], header))
    return found


def shape(statement):
    """A statement with its values taken out. PostgreSQL keeps one a connection had prepared before the counters were reset
    with its values as written, and any other with $1, $2: the same statement, so it must be known as one."""
    statement = re.sub(r"/\*.*?\*/", "", statement)
    statement = re.sub(r"'(?:[^']|'')*'|\$\d+|\b\d+\b", "?", statement)
    statement = re.sub(r"\?(?:\s*,\s*\?)+", "?", statement)
    return re.sub(r"\s+\)", ")", statement).strip()


def statements(folder):
    """The shapes of every statement the run explained."""
    path = folder / "plans.txt"
    lines = path.read_text().splitlines() if path.exists() else []
    return {shape(line.split(" | ", 1)[-1]) for line in lines if line.startswith("### ")}


def lost_indexes(first, baseline, second):
    """The hot statements of the candidate that read a whole growing table where the baseline didn't: (table, shape) to
    header. Whatever it cost the baseline, since a job is often cheaper in its run, which has less data than the last. And
    in every one of the candidate's runs that had the statement, as a slower figure must be in both: with little data, or
    little in it, PostgreSQL reads a table whole though its index is there, which says nothing of the code."""
    def whole(folder, at_least):
        return {(table, shape(statement)) for table, statement, _ in scans(folder, at_least)}

    before = whole(baseline, 0)
    runs = [(whole(run, 0), statements(run)) for run in (first, second)]
    return {(table, shape(statement)): header for run in (first, second) for table, statement, header in scans(run)
            if (table, shape(statement)) not in before
            and all((table, shape(statement)) in read or shape(statement) not in ran for read, ran in runs)}


def compare(first, baseline, second):
    """Prints each figure of the three runs and whether the candidate made it worse; returns the regressions."""
    runs = [figures(first), figures(baseline), figures(second)]
    regressions = []
    print(f"{'':24}{'candidate':>12}{'baseline':>12}{'candidate':>12}  verdict")
    for name, (base, unit) in runs[1].items():
        ours = [run.get(name, (None, unit))[0] for run in (runs[0], runs[2])]
        if base is None or None in ours:
            print(f"{name:24}{'not measured by every run':>36}")
            continue
        limit = max(base * (1 + WORSE_BY), base + FLOORS[unit])
        worse = all(value > limit for value in ours)
        if worse:
            regressions.append(name)
        shown = [f"{value:.0f} {unit if unit == 'ms' else ''}".strip() for value in (ours[0], base, ours[1])]
        print(f"{name:24}{shown[0]:>12}{shown[1]:>12}{shown[2]:>12}  {'WORSE' if worse else 'ok'}")
    return regressions


def main():
    if sys.argv[1] == "--scans":
        found = scans(pathlib.Path(sys.argv[2]))
        print("\n".join(f"{table}: {header[:360]}" for table, _, header in found))
        sys.exit(0 if found else 1)
    if sys.argv[1] == "--compare":
        first, baseline, second = (pathlib.Path(folder) for folder in sys.argv[2:5])
        regressions = compare(first, baseline, second)
        # A whole growing table read by the candidate but not the baseline is a lost index, whatever its time.
        lost = lost_indexes(first, baseline, second)
        for (table, _), header in sorted(lost.items()):
            print(f"\nReads the whole of {table}, which the baseline didn't: {header[:360]}")
        if regressions or lost:
            sys.exit(f"\nWorse in both of the candidate's runs, by more than {WORSE_BY:.0%}: {', '.join(regressions) or 'nothing'}; "
                     f"whole growing tables newly read: {len(lost)}")
        print("\nNo regression: nothing is worse in both of the candidate's runs, and no hot statement newly reads a whole growing table.")
        return
    folder = pathlib.Path(sys.argv[1])
    whole = [f"{table}: {header[:360]}" for table, _, header in scans(folder)] or ["None."]
    for title, lines in (("The API", api(folder)), ("The agents", agents(folder)), ("The most each pod used, then the whole node and the generators", pods(folder)),
                         ("Hot statements that read a whole growing table (plans.txt)", whole)):
        print(f"\n{title}\n" + "\n".join(f"  {line}" for line in lines))


if __name__ == "__main__":
    main()
