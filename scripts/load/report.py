#!/usr/bin/env python3
"""What a load test saw (scripts/load/run.sh): the API's times by kind and phase against their budgets, the slowest routes, the
agents' streams, and the most each pod used. Reads the run's folder; prints text."""
import json
import pathlib
import sys

BUDGETS = {"read": 150, "write": 300, "booking": 500, "admin": 150}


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


def main():
    folder = pathlib.Path(sys.argv[1])
    for title, lines in (("The API", api(folder)), ("The agents", agents(folder)), ("The most each pod used, then the whole node and the generators", pods(folder))):
        print(f"\n{title}\n" + "\n".join(f"  {line}" for line in lines))


if __name__ == "__main__":
    main()
