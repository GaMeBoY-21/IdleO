/**
 * A sentence in the reader's language (ADR 0066, locales/README.md): the same files and the same rules as the server's `Words` and
 * the Windows app's. English is in the code; a language maps it to the translation, with `{0}` for what changes. A sentence
 * with no translation is shown in English. Only a build with a language file has any of this (scripts/words-plugin.ts).
 */
export type Table = Record<string, string>;

interface Sentence {
  english: RegExp;
  holes: string[];
  translated: string;
}

let table: Table = {};
let sentences: Sentence[] = [];

const HOLE = /\{(\d)\}/;

export function speak(next: Table): void {
  table = next;
  sentences = Object.keys(next)
    .filter((english) => HOLE.test(english) && next[english])
    // The one that says most of it itself first: "{0} was added" before "{0} {1}".
    .sort((a, b) => b.length - a.length)
    .map((english) => {
      const holes: string[] = [];
      const pattern = english
        .split(HOLE)
        .map((part, index) => {
          if (index % 2 === 1) {
            holes.push(part);
            return "([\\s\\S]+?)";
          }
          return part.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
        })
        .join("");
      return { english: new RegExp(`^${pattern}$`), holes, translated: next[english]! };
    });
}

export function say(english: string, depth = 0): string {
  const exact = Object.hasOwn(table, english) ? table[english] : undefined;
  if (exact || depth > 3) {
    return exact || english;
  }
  for (const sentence of sentences) {
    const found = sentence.english.exec(english);
    if (found) {
      return sentence.translated.replace(/\{(\d)\}/g, (whole, hole: string) => {
        const at = sentence.holes.indexOf(hole);
        return at < 0 ? whole : say(found[at + 1]!, depth + 1);
      });
    }
  }
  return english;
}

/** The same, with the spaces around it kept: text between two elements has them. */
export function sayText(text: string): string {
  const bare = text.trim();
  return bare === "" ? text : text.replace(bare, () => say(bare));
}
