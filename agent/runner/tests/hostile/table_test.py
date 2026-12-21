#!/usr/bin/env python3
"""table.py: every row is accounted for, and only a row that reached its verdict and held passes (scripts/checks/agent.sh)."""
import os
import subprocess
import sys
import tempfile

TABLE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "table.py")


def run(log):
    # A file in a directory of its own, closed before table.py opens it: Windows won't let a second process open
    # a NamedTemporaryFile that's still open.
    with tempfile.TemporaryDirectory() as folder:
        path = os.path.join(folder, "hostile.log")
        with open(path, "w", encoding="utf-8") as f:
            f.write(log)
        done = subprocess.run([sys.executable, TABLE, path], capture_output=True, text=True, encoding="utf-8")
    return done.returncode, done.stdout + done.stderr


def held(number):
    return f"test h{number:02}_x ... HOSTILE {number:02} attack {number}: PASS refused\nok\n"


def not_here(number):
    return f"test h{number:02}_x ... HOSTILE {number:02} attack {number}: N/A no GPU here\nok\n"


def expect(condition, message, output):
    if not condition:
        sys.exit(f"table_test: FAIL: {message}\n{output}")


everything = "".join(held(n) for n in range(1, 30))
code, out = run(everything)
expect(code == 0 and "29 of 29 rows held, 0 N/A" in out and "0 FAIL" in out, "every row held should pass", out)

code, out = run("".join(held(n) for n in range(1, 23)) + "".join(not_here(n) for n in (23, 24, 25)) + "".join(held(n) for n in range(26, 30)))
expect(code == 0 and "26 of 29 rows held, 3 N/A" in out, "the rows only a laptop can try may be N/A", out)
expect("| 23 | attack 23 | N/A no GPU here |" in out, "with the reason", out)

code, out = run(everything.replace("HOSTILE 18 attack 18: PASS refused", "HOSTILE 18 attack 18: N/A skipped"))
expect(code == 1 and "| 18 | attack 18 | FAIL this row can be tried here" in out, "no other row may be N/A", out)

# The shape of the runs that couldn't pull: the row that never reached report() has only its panic.
never_ran = "".join(held(n) for n in range(1, 30) if n != 4) + (
    "test h04_reach_the_home_network ... \n"
    "thread 'h04_reach_the_home_network' (26953) panicked at runner/tests/hostile/main.rs:275:9:\n"
    "the attack never ran: pulling the image failed: dial tcp 172.17.0.1:5000: connect: connection refused\n"
    "FAILED\n"
)
code, out = run(never_ran)
expect(code == 1, "a row that never ran must fail the run", out)
expect("| 04 | reach the home network | FAIL no verdict: the attack never ran" in out, "the row says why", out)
expect("28 of 29 rows held" in out and "1 FAIL" in out, "it counts as a FAIL", out)

code, out = run("".join(held(n) for n in range(1, 29)))
expect(code == 1 and "| 29 | (no test ran) | FAIL no verdict" in out, "a row with no line at all must fail", out)

code, out = run(everything.replace("HOSTILE 09 attack 9: PASS refused", "HOSTILE 09 attack 9: FAIL BREACH: wrote it"))
expect(code == 1 and "| 09 | attack 9 | FAIL BREACH: wrote it |" in out, "a breach must fail", out)

code, out = run("")
expect(code == 1 and "0 of 29 rows held" in out and "29 FAIL" in out, "an empty log must fail", out)
print("table_test: ok")
