#!/usr/bin/env python3
"""Collects every English sentence people read into a language's file (ADR 0066, locales/README.md).

  python3 scripts/words.py de

Writes locales/de.json: what's new is added with an empty translation, what's gone from the code is dropped, and what's
translated is kept. The sites' sentences come from their syntax trees (web/scripts/words-extract.ts, so web/ must be installed);
the server's and the Windows app's from their text and the values put into it."""
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JAVA = ROOT / "control-plane/src/main/java"
RUST = [ROOT / "agent" / part for part in ("brand/src", "tray/src", "setup/src", "launcher/src")]
PAGES = [ROOT / "agent/tray/assets", ROOT / "agent/setup/assets"]
LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')


def reads(text):
    """Words, not SQL, a key, a path or a pattern."""
    bare = re.sub(r"\{\d\}", "", text)
    return (
        re.search(r"[A-Za-z]{2}", bare) is not None
        and " " in text.strip()
        and re.match(r"(select|insert|update|delete|with|where|from|and|order|join|on) ", text.strip()) is None
        and re.search(r"(^|\s):\w|<\w+>|\(\?|\\[dsw]|=\s*\{|^\W*[a-z_.]+ = ", text) is None
    )


def unescape(text):
    try:
        return json.loads(f'"{text}"')
    except ValueError:
        # A pattern's or another language's escape: no sentence.
        return ""


def chains(source):
    """Each Java expression that adds text and values together, as one sentence with `{0}` for each value."""
    source = re.sub(r'"""[\s\S]*?"""', '""', source)
    source = re.sub(r"/\*[\s\S]*?\*/|^\s*//.*$", "", source, flags=re.M)
    at = 0
    while match := LITERAL.search(source, at):
        start, at = match.start(), match.end()
        line = source[source.rfind("\n", 0, start) + 1 : start]
        logged = re.search(r"\blog\.\w+\(|throw new Illegal|@(Scheduled|Value|\w*Mapping)\(", source[max(0, start - 160) : start].split(";")[-1])
        sentence, holes = unescape(match.group(1)), 0
        # A value before the text: `name + " needs an update"`.
        if re.search(r"[\w)\]]\s*\+\s*$", line) or re.search(r"[\w)\]]\s*\+\s*$", source[max(0, start - 80) : start]):
            sentence, holes = "{0}" + sentence, 1
        while plus := re.compile(r"\s*\+\s*").match(source, at):
            next_at = plus.end()
            if literal := LITERAL.match(source, next_at):
                sentence += unescape(literal.group(1))
                at = literal.end()
                continue
            depth, end = 0, next_at
            while end < len(source):
                letter = source[end]
                if letter == '"':
                    end = LITERAL.match(source, end).end() if LITERAL.match(source, end) else end + 1
                    continue
                if letter in "([{":
                    depth += 1
                elif letter in ")]}":
                    if depth == 0:
                        break
                    depth -= 1
                elif depth == 0 and letter in "+,;?:":
                    break
                end += 1
            sentence += f"{{{holes}}}"
            holes += 1
            # What's inside a value's brackets may be a sentence of its own.
            yield from chains(source[next_at:end])
            at = end
        if not logged and holes < 10:
            yield sentence


def rust(source):
    source = re.split(r"#\[cfg\(test\)\]", source)[0]
    source = re.sub(r"^\s*//.*$", "", source, flags=re.M)
    for match in re.finditer(r'"((?:[^"\\]|\\[\s\S])*)"', source):
        if re.search(r"tracing::\w+!\($|expect\($", re.sub(r"[^(]*$", "", source[max(0, match.start() - 60) : match.start()])):
            continue
        text = re.sub(r"\\\n\s*", "", match.group(1))
        count = iter(range(10))
        yield unescape(re.sub(r"\{[^{}]*\}", lambda _: "{%d}" % next(count, 9), text))


def on_the_sites():
    """Already told from code by their syntax, so one word ("yesterday") is a sentence too."""
    sites = subprocess.run(["node", "scripts/words-extract.ts"], cwd=ROOT / "web", check=True, capture_output=True, text=True)
    return {json.loads(line) for line in sites.stdout.splitlines()}


def elsewhere():
    for file in JAVA.rglob("*.java"):
        yield from chains(file.read_text())
    for folder in RUST:
        for file in folder.rglob("*.rs"):
            yield from rust(file.read_text())
    for folder in PAGES:
        for file in folder.glob("*"):
            text = file.read_text() if file.suffix in (".js", ".html") else ""
            yield from (unescape(one) for one in re.findall(r'text: "((?:[^"\\]|\\.)*)"|', text))
            yield from (one.strip() for one in re.findall(r">([^<>{}]*[A-Za-z]{2}[^<>{}]*)<", text if file.suffix == ".html" else ""))
            yield from (unescape(one) for one in re.findall(r'"((?:[^"\\\n]|\\.)*)"', text if file.suffix == ".js" else ""))


def main():
    if len(sys.argv) != 2 or not re.fullmatch(r"[a-z]{2,3}(-[A-Z]{2})?", sys.argv[1]):
        sys.exit("usage: python3 scripts/words.py <language>, such as de or pt-BR")
    file = ROOT / "locales" / f"{sys.argv[1]}.json"
    before = json.loads(file.read_text()) if file.exists() else {}
    now = {}
    sites = on_the_sites()
    for sentence in sorted(sites | {re.sub(r"[ \t]+", " ", one).strip() for one in elsewhere()}):
        if sentence in sites or reads(sentence) or sentence in before or re.fullmatch(r"[A-Z][A-Za-z'’]+|[a-z]+['’]s", sentence):
            now[sentence] = before.get(sentence, "")
    file.write_text(json.dumps(now, ensure_ascii=False, indent=1) + "\n")
    todo = sum(1 for translated in now.values() if not translated)
    print(f"{file.relative_to(ROOT)}: {len(now)} sentences, {todo} to translate, {len(before.keys() - now.keys())} dropped")


if __name__ == "__main__":
    main()
