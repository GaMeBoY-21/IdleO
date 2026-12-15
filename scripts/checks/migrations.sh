#!/usr/bin/env bash
# Expand and contract (ADR 0046): a release's migrations run before its canary, while the release before still serves,
# and a canary may be rolled back to it, so every migration must work with both. Additive changes ship any time;
# dropping, renaming or changing the type of anything happens only in a later release, once nothing reads the old
# shape. A new migration that contains DROP, RENAME or ALTER ... TYPE (outside comments) fails this check unless the
# file says why it is safe, in a line of its own:
#
#   -- contract: <what goes and why>, safe since <the release since which nothing reads it>
#
# The migrations up to V61, written before this rule, are as they are (Flyway's checksums forbid editing them).
#
# And no migration holds a lock on a table that's already there for longer than a moment (ADR 0074): writes to it
# queue behind the lock until the migration commits. Flyway waits at most a second for any lock (application.yaml's
# lock_timeout), and this refuses a statement that, once it has its lock, reads or rewrites the whole table under it:
# an index built without CONCURRENTLY, a foreign key or check added without NOT VALID, a primary key or unique
# constraint not made from an index built first, SET NOT NULL, a column type changed, a column added with a volatile
# default, an UPDATE or DELETE (its rows stay locked until the migration commits), and VACUUM FULL, CLUSTER, REINDEX,
# LOCK TABLE and REFRESH MATERIALIZED VIEW without CONCURRENTLY. A table the same migration creates is exempt; any
# other is let through only with a line saying why the lock is brief:
#
#   -- lock: <why it's held for less than a second, such as the table's size>
#
# An index built or dropped CONCURRENTLY blocks no write, but waits for every transaction open when it starts, and a
# build that fails leaves an invalid index and a failed row in Flyway's history that only a person can clear. So it
# lifts the limit for itself, runs outside a transaction and holds nothing else:
#
#   V<n>__<name>.sql        set lock_timeout = '10min'; create index concurrently ...; set lock_timeout = '1s';
#   V<n>__<name>.sql.conf   executeInTransaction=false
#
# The migrations up to V121, written before this rule, are as they are.
#
# And a contract that drops a column whose data a job is still moving first proves, on the database it runs on, that
# the job is done, by calling its gate before the drop; the gate stops the migration, and so the release, otherwise:
#
#   messaging.messages.body (ADR 0079)    select messaging.refuse_unless_every_message_is_sealed();
#
#   scripts/checks/migrations.sh [folder]     the control plane's migrations by default
#
# scripts/checks/control-plane.sh runs it first; scripts/k8s/canary-test.sh shows it refusing one.
set -euo pipefail
cd "$(dirname "$0")/../.."
folder="${1:-control-plane/src/main/resources/db/migration}"
python3 - "$folder" <<'PY'
import pathlib, re, sys
LAST_BEFORE_THE_RULE = 61
LAST_BEFORE_THE_LOCK_RULE = 121
RULE = """A migration runs before its release's canary, while the release before still serves, so it must work with both
(ADR 0046, "Expand and contract"). Add columns and tables any time; drop, rename or change the type of one only in a
later release, once no release that runs reads it, and say so in the file:

  -- contract: <what goes and why>, safe since <the release since which nothing reads it>"""
contract = re.compile(r"^-- contract: \S.*, safe since \S+\s*$", re.M)
risky = [
    ("DROP", re.compile(r"\bdrop\b", re.I)),
    ("RENAME", re.compile(r"\brename\b", re.I)),
    ("ALTER ... TYPE", re.compile(r"\balter\b[^;]*\btype\b", re.I)),
]
LOCK_RULE = """A migration runs while the release before serves, in one transaction, and a statement's lock on a table stays
until it commits: writes to the table wait meanwhile (ADR 0074). Build an index CONCURRENTLY, alone in its migration;
add a foreign key or check NOT VALID and VALIDATE CONSTRAINT it in the next; make a primary key or unique constraint
USING INDEX one built concurrently; backfill rows from a job in batches, not in a migration. If the lock is brief
anyway (the table is small, or new in this release), say so in the file:

  -- lock: <why it's held for less than a second>"""
brief = re.compile(r"^-- lock: \S.*$", re.M)
NAME = r"(?:\"?[\w]+\"?\.)?\"?[\w]+\"?"
created = re.compile(rf"\bcreate\s+(?:unlogged\s+)?table\s+(?:if\s+not\s+exists\s+)?({NAME})", re.I)
VOLATILE = r"(?:gen_random_uuid|uuidv[47]|uuid_generate_\w+|random|clock_timestamp|timeofday|nextval)\s*\("


def table(name):
    return name.replace('"', "").lower()


def locks_held(code):
    statements = [" ".join(part.split()) for part in code.split(";") if part.strip()]
    new = {table(match.group(1)) for statement in statements for match in [created.search(statement)] if match}
    held = []

    def existing(name):
        return table(name) not in new

    for statement in statements:
        lower = statement.lower()
        index = re.match(rf"create\s+(?:unique\s+)?index\s+(?!concurrently\b).*?\bon\s+(?:only\s+)?({NAME})", lower)
        if index and existing(index.group(1)):
            held.append(f"an index on {table(index.group(1))} built without CONCURRENTLY")
        alter = re.match(rf"alter\s+table\s+(?:if\s+exists\s+)?(?:only\s+)?({NAME})\s+(.*)", lower)
        if alter and existing(alter.group(1)):
            name, rest = table(alter.group(1)), alter.group(2)
            if re.search(r"\badd\s+(?:constraint\s+\S+\s+)?(?:foreign\s+key|check)\b", rest) and "not valid" not in rest:
                held.append(f"a constraint on {name} that checks every row (add it NOT VALID)")
            if re.search(r"\badd\s+(?:constraint\s+\S+\s+)?(?:primary\s+key|unique)\b", rest) and "using index" not in rest:
                held.append(f"a key on {name} that builds its index under the lock (USING INDEX one built first)")
            if re.search(r"\bset\s+not\s+null\b", rest):
                held.append(f"SET NOT NULL on {name}, which reads every row")
            if re.search(r"\balter\s+(?:column\s+)?\S+\s+(?:set\s+data\s+)?type\b", rest):
                held.append(f"a column type changed on {name}, which rewrites it")
            if re.search(rf"\badd\s+(?:column\s+)?(?:if\s+not\s+exists\s+)?\S+\s+[^,]*\bdefault\s+[^,]*{VOLATILE}", rest):
                held.append(f"a column added to {name} with a volatile default, which rewrites it")
        change = re.match(rf"(?:with\b.*?\)\s*)?(update\s+(?:only\s+)?|delete\s+from\s+(?:only\s+)?)({NAME})", lower)
        if change and existing(change.group(2)):
            held.append(f"{change.group(1).split()[0].upper()} on {table(change.group(2))}, whose rows stay locked until the migration commits")
        if re.match(r"(?:vacuum\s+(?:\(\s*)?full|cluster\b|lock\s+(?:table\s+)?\S|reindex\s+(?!.*\bconcurrently\b)|refresh\s+materialized\s+view\s+(?!concurrently\b))", lower):
            held.append(f"'{statement[:40]}', which holds the table for as long as it runs")
    return held


CONCURRENT = """An index built or dropped CONCURRENTLY waits for every transaction open when it starts, and a failed build leaves
an invalid index and a failed row in Flyway's history (ADR 0074). Give it a migration of its own, lift the lock limit
for it and put the limit back, and run it outside a transaction:

  V<n>__<name>.sql        set lock_timeout = '10min';
                          create index concurrently <name> on <table> (...);
                          set lock_timeout = '1s';
  V<n>__<name>.sql.conf   executeInTransaction=false"""
concurrent_statement = re.compile(
    r"^(?:create\s+(?:unique\s+)?index\s+concurrently|drop\s+index\s+concurrently|reindex\s+\w+\s+concurrently)\b")
lock_limit = re.compile(r"^set\s+lock_timeout\s*(?:=|to)\s*'([^']+)'$")


def concurrent_shape(path, code):
    statements = [" ".join(part.split()).lower() for part in code.split(";") if part.strip()]
    if not any(re.search(r"\bconcurrently\b", statement) for statement in statements):
        return []
    wrong = []
    conf = path.with_name(path.name + ".conf")
    if not conf.exists() or not re.search(r"^executeInTransaction\s*=\s*false\s*$", conf.read_text(), re.M):
        wrong.append(f"no {conf.name} saying executeInTransaction=false")
    first, last = lock_limit.match(statements[0]), lock_limit.match(statements[-1])
    if not first or len(statements) < 3:
        wrong.append("doesn't start by lifting the lock limit (set lock_timeout = '10min')")
    if not last or last.group(1) != "1s":
        wrong.append("doesn't end by putting the lock limit back (set lock_timeout = '1s')")
    others = [statement for statement in statements[1:-1] if not concurrent_statement.match(statement)]
    if others:
        wrong.append(f"holds more than concurrent index statements ('{others[0][:40]}')")
    return wrong


GATE_RULE = """Dropping a column whose data a job is still moving would lose what it hasn't moved. The migration calls the job's
gate first, which stops it, and so the release, until the job has reported it's done on that database:

  messaging.messages.body (ADR 0079): select messaging.refuse_unless_every_message_is_sealed();"""
GATES = [
    (
        "messaging.messages.body",
        re.compile(
            r"\balter\s+table\s+(?:if\s+exists\s+)?(?:only\s+)?\"?messaging\"?\.\"?messages\"?\s+[^;]*?"
            r"\bdrop\s+(?:column\s+)?(?:if\s+exists\s+)?\"?body\"?(?!\w)",
            re.I),
        re.compile(r"\bselect\s+messaging\.refuse_unless_every_message_is_sealed\s*\(\s*\)", re.I),
    ),
]


def ungated(code):
    missing = []
    for column, drop, gate in GATES:
        dropped = drop.search(code)
        called = gate.search(code)
        if dropped and (not called or called.start() > dropped.start()):
            missing.append(column)
    return missing


rules = set()
problems = []
# Two migrations of one version (two sessions each took the next number) stop Flyway, and every start with it.
versions = {}
for path in pathlib.Path(sys.argv[1]).glob("V*__*.sql"):
    versions.setdefault(int(re.match(r"V(\d+)__", path.name).group(1)), []).append(path.name)
for version, names in sorted(versions.items()):
    if len(names) > 1:
        problems.append(f"V{version} is taken twice: {', '.join(sorted(names))}; renumber the one not yet on main")
for path in sorted(pathlib.Path(sys.argv[1]).glob("V*__*.sql")):
    version = int(re.match(r"V(\d+)__", path.name).group(1))
    if version <= LAST_BEFORE_THE_RULE:
        continue
    text = path.read_text()
    code = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
    code = re.sub(r"--[^\n]*", " ", code)
    # A function's body runs when it's called, not when the migration defines it (a DO block's runs now, and stays).
    code = re.sub(r"\bas\s+\$(\w*)\$.*?\$\1\$", " ", code, flags=re.S | re.I)
    found = [name for name, pattern in risky if pattern.search(code)]
    for column in ungated(code):
        problems.append(f"{path.name}: drops {column} without calling its gate first")
        rules.add(GATE_RULE)
    if found and not contract.search(text):
        problems.append(f"{path.name}: {', '.join(found)} without a '-- contract: ..., safe since ...' line")
    if version > LAST_BEFORE_THE_LOCK_RULE and not brief.search(text):
        held = locks_held(code)
        if held:
            problems.append(f"{path.name}: {'; '.join(held)}, without a '-- lock: ...' line")
            rules.add(LOCK_RULE)
    if found and not contract.search(text):
        rules.add(RULE)
    if version > LAST_BEFORE_THE_LOCK_RULE:
        shape = concurrent_shape(path, code)
        if shape:
            problems.append(f"{path.name}: builds an index concurrently but {'; '.join(shape)}")
            rules.add(CONCURRENT)
if problems:
    print("migrations: " + "\nmigrations: ".join(problems), file=sys.stderr)
    for rule in sorted(rules):
        print("\n" + rule, file=sys.stderr)
    sys.exit(1)
PY
