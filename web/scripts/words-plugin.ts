import { existsSync, readdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import type { Plugin } from "vite";

/** Where the languages are: locales/, or for the sweep's local build its pseudo-languages' own folder (scripts/pseudo-words.ts). */
const folder = process.env.IDLEO_LOCALES
  ? `${resolve(process.env.IDLEO_LOCALES)}/`
  : fileURLToPath(new URL("../../locales/", import.meta.url));
if (process.env.IDLEO_LOCALES && process.env.IDLEO_DEPLOYMENT !== "local") {
  throw new Error("IDLEO_LOCALES is for a local build alone: a deployed one speaks what's in locales/");
}
const source = fileURLToPath(new URL("../src/", import.meta.url));

/** The languages there are beside English, by their files. */
export const languages = (): string[] =>
  existsSync(folder)
    ? readdirSync(folder)
        .filter((file) => file.endsWith(".json"))
        .map((file) => file.slice(0, -".json".length))
    : [];

/** A language's words, without the ones nobody has translated yet. */
export const wordsOf = (language: string): Record<string, string> =>
  Object.fromEntries(
    Object.entries(
      JSON.parse(readFileSync(`${folder}${language}.json`, "utf8")) as Record<string, string>,
    ).filter(([, translated]) => translated.trim() !== ""),
  );

const ENGLISH = `export const languages = {};
export const say = (text) => text;
export const speak = () => {};`;

/**
 * The one place the sites become more than English (ADR 0066, locales/README.md). With no language file, `virtual:words` says
 * everything as it's written and nothing else is in the build. With one, it loads the reader's, and the app's own JSX goes
 * through src/words/jsx-runtime.ts, which says each word in it. The website's pages are drawn in each language as they're built
 * (`inPage`), and carry their language's words for their few scripts.
 */
export function words({ found = languages(), inPage = false } = {}): Plugin {
  const given = "\0idleo-words";
  return {
    name: "idleo-words",
    enforce: "pre",
    resolveId(id, importer) {
      if (id === "virtual:words") {
        return given;
      }
      if (id.startsWith("\0idleo-words:")) {
        return id;
      }
      if (
        found.length > 0 &&
        id === "react/jsx-runtime" &&
        importer &&
        // Ours, and Radix's: a dialog's title and a tab are elements it makes from the words it's given.
        (importer.startsWith(source) || importer.includes("/@radix-ui/")) &&
        !importer.startsWith(`${source}words/`)
      ) {
        return `${source}words/jsx-runtime.ts`;
      }
      return undefined;
    },
    /** In English alone `say` does nothing, so the calls aren't in the build either: the layer costs no byte until
     * it's used. A call is on one line: a sentence of several is named first. */
    transform(code, id) {
      const imported = 'import { say } from "virtual:words";\n';
      return found.length === 0 && id.startsWith(source) && code.includes(imported)
        ? { code: code.replace(imported, "\n").replace(/(?<![\w.])say\(/g, "("), map: null }
        : undefined;
    },
    load(id) {
      if (id === given) {
        return found.length === 0
          ? ENGLISH
          : inPage
            ? `import { say, speak } from ${JSON.stringify(`${source}words/say.ts`)};
const given = globalThis.document?.getElementById("words")?.textContent;
if (given) speak(JSON.parse(given));
export { say, speak };
export const languages = {};`
            : `export { say, speak } from ${JSON.stringify(`${source}words/say.ts`)};
export const languages = {${found
                .map(
                  (language) =>
                    `${JSON.stringify(language)}: () => import(${JSON.stringify(`\0idleo-words:${language}`)})`,
                )
                .join(", ")}};`;
      }
      return id.startsWith("\0idleo-words:")
        ? `export default ${JSON.stringify(wordsOf(id.slice("\0idleo-words:".length)))};`
        : undefined;
    },
  };
}
