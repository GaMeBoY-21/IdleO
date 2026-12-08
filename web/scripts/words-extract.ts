// Every English sentence the sites show (ADR 0066, locales/README.md), one JSON string a line, for scripts/words.py: the text of each
// element as src/words/jsx-runtime.ts meets it, and every other piece of text that reads like words rather than code.
import { globSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import ts from "typescript";

const web = fileURLToPath(new URL("../", import.meta.url));
const found = new Set<string>();

/** Words, not a class list, a path, a key or a pattern: it starts with a capital, or it's several words with a sentence's marks. */
const reads = (text: string): boolean =>
  /\p{L}{2}/u.test(text) &&
  !/=>|[{};]\s|\bvar\(|^https?:/.test(text) &&
  (/^(\{\d\} ?)?\p{Lu}(\p{Ll}|\s)/u.test(text) ||
    /^\d+ · /.test(text) ||
    (/\s/.test(text) &&
      /^[\p{L}\d{]/u.test(text) &&
      /[.,!?'’]|\s\p{Ll}+\s/u.test(text) &&
      !/[a-z]-[a-z0-9[]+(\s|$)/.test(text)));

const add = (text: string) => {
  const bare = text.replace(/\s+/g, " ").trim();
  if (bare !== "" && !/\{\d\d\}/.test(bare) && /\p{L}{2}/u.test(bare.replace(/\{\d\}/g, ""))) {
    found.add(bare);
  }
};

/** A template's text with `{0}` for each value in it. */
const template = (node: ts.TemplateExpression): string =>
  node.head.text + node.templateSpans.map((span, index) => `{${index}}${span.literal.text}`).join("");

/** JSX's own rule for text across lines: each line trimmed, joined by a space. */
const jsxText = (text: string): string =>
  /\n/.test(text)
    ? text
        .split("\n")
        .map((line, index, all) =>
          (index > 0 ? line.trimStart() : line).replace(index < all.length - 1 ? /\s+$/ : /$^/, ""),
        )
        .filter((line) => line !== "")
        .join(" ")
    : text;

const CODE = new Set([
  "className",
  "id",
  "key",
  "href",
  "type",
  "name",
  "d",
  "viewBox",
  "style",
  "role",
  "rel",
  "autoComplete",
  "htmlFor",
]);
const decode = (text: string) =>
  text.replace(
    /&apos;|&rsquo;|&quot;|&amp;|&nbsp;|&larr;|&rarr;/g,
    (entity) =>
      ({
        "&apos;": "'",
        "&rsquo;": "’",
        "&quot;": '"',
        "&amp;": "&",
        "&nbsp;": " ",
        "&larr;": "←",
        "&rarr;": "→",
      })[entity]!,
  );

function visit(node: ts.Node): void {
  if (ts.isImportDeclaration(node) || ts.isTypeNode(node)) {
    return;
  }
  if (ts.isJsxElement(node) || ts.isJsxFragment(node)) {
    let hole = 0;
    const sentence = node.children
      .map((child) => {
        if (ts.isJsxText(child)) {
          return decode(jsxText(child.text));
        }
        if (ts.isJsxExpression(child) && child.expression && ts.isStringLiteralLike(child.expression)) {
          return child.expression.text;
        }
        return ts.isJsxExpression(child) && !child.expression ? "" : `{${hole++}}`;
      })
      .join("");
    add(sentence);
  } else if (
    ts.isJsxAttribute(node) &&
    ts.isIdentifier(node.name) &&
    CODE.has(node.name.text) &&
    // A component's `name` is a label; an element's is a field's.
    !(node.name.text === "name" && /^[A-Z]/.test(node.parent.parent.tagName.getText()))
  ) {
    return;
  } else if (ts.isStringLiteralLike(node) && reads(node.text)) {
    add(node.text);
  } else if (ts.isTemplateExpression(node) && reads(template(node))) {
    add(template(node));
  }
  ts.forEachChild(node, visit);
}

for (const file of globSync("src/**/*.{ts,tsx}", { cwd: web })) {
  if (!/\.(test|gen)\.|\/(gallery|test|motion|words)\//.test(file)) {
    visit(ts.createSourceFile(file, readFileSync(web + file, "utf8"), ts.ScriptTarget.Latest, true));
  }
}
for (const text of [...found].sort()) {
  console.log(JSON.stringify(text));
}
