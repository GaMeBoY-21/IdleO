// Two languages nobody speaks, for the sweep alone (web/README.md "The sweep", ADR 0066): every English sentence the sites show,
// accented and 40% longer between brackets, `[Ŝîĝñ îñ ~~~]`. One runs left to right (en-XA), one right to left (ar-XB). What's
// still plain English on a page built with them skipped the language layer, and what breaks breaks in German or Arabic too.
//
//   node scripts/pseudo-words.ts <folder>    writes <folder>/en-XA.json and ar-XB.json
//
// A build reads them from there with IDLEO_LOCALES=<folder> (scripts/words-plugin.ts), which only a local build may set.
import { spawnSync } from "node:child_process";
import { mkdirSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";

/** Each letter with a mark of its own: taken off again (`normalize("NFD")` without its marks), the English is back. */
const MARKS: Record<string, string> = {
  a: "́",
  e: "́",
  i: "̂",
  o: "̈",
  u: "́",
  c: "́",
  g: "̂",
  n: "̃",
  s: "̂",
  y: "́",
};

export function pseudo(english: string): string {
  const said = english
    .split(/(\{\d\})/)
    .map((part) =>
      /^\{\d\}$/.test(part)
        ? part
        : part.replace(/[a-z]/gi, (letter) =>
            `${letter}${MARKS[letter.toLowerCase()] ?? ""}`.normalize("NFC"),
          ),
    )
    .join("");
  const longer = Math.max(1, Math.round(english.replace(/\{\d\}/g, "").length * 0.4) - 3);
  // Broken up as words are, so it wraps where they would.
  const more = Array.from({ length: longer }, (_, index) => (index % 7 === 6 ? " " : "~")).join("");
  return `[${said} ${more.trim()}]`;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const to = process.argv[2];
  if (!to) {
    console.error("usage: node scripts/pseudo-words.ts <folder>");
    process.exit(2);
  }
  const extract = fileURLToPath(new URL("words-extract.ts", import.meta.url));
  const found = spawnSync(process.execPath, [extract], { encoding: "utf8", maxBuffer: 1 << 26 });
  if (found.status !== 0) {
    console.error(found.stderr);
    process.exit(1);
  }
  const sentences = found.stdout
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line) as string);
  const table = Object.fromEntries(sentences.map((english) => [english, pseudo(english)]));
  mkdirSync(to, { recursive: true });
  for (const language of ["en-XA", "ar-XB"]) {
    writeFileSync(resolve(to, `${language}.json`), JSON.stringify(table));
  }
  console.log(`${sentences.length} sentences in en-XA and ar-XB`);
}
